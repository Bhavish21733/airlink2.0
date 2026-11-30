import crypto from "node:crypto";

const CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

export function generatePairingCode(length = 8) {
  const bytes = crypto.randomBytes(length);
  let out = "";
  for (let i = 0; i < length; i++) {
    out += CODE_ALPHABET[bytes[i] % CODE_ALPHABET.length];
  }
  return out;
}

export function normalizeCode(raw) {
  return String(raw || "")
    .toUpperCase()
    .replace(/[^A-Z0-9]/g, "");
}

export class PairingError extends Error {
  constructor(statusCode, message) {
    super(message);
    this.statusCode = statusCode;
  }
}

/**
 * Ephemeral store used in unit/integration tests.
 */
export class InMemoryPairingStore {
  constructor({ nowFn = () => Date.now() } = {}) {
    this.nowFn = nowFn;
    this.codes = new Map();
    this.grants = new Map();
    this.devices = new Map();
  }

  async registerDevice({ uid, deviceId, deviceName, role, platform, fcmToken = null }) {
    this.devices.set(`${uid}:${deviceId}`, {
      uid,
      deviceId,
      deviceName,
      role,
      platform,
      fcmToken,
      updatedAtMs: this.nowFn()
    });
  }

  async getDevice({ uid, deviceId }) {
    return this.devices.get(`${uid}:${deviceId}`) || null;
  }

  async createCode({ uid, deviceId, deviceName, role, ttlSeconds }) {
    const code = generatePairingCode(8);
    const now = this.nowFn();
    const record = {
      code,
      ownerUid: uid,
      managedDeviceId: deviceId,
      managedDeviceName: deviceName || "Android Device",
      role: role || "managed",
      createdAtMs: now,
      expiresAtMs: now + ttlSeconds * 1000,
      used: false
    };
    this.codes.set(code, record);
    return {
      code,
      expiresAt: new Date(record.expiresAtMs).toISOString()
    };
  }

  async claimCode({ uid, code, controllerDeviceId, clientType }) {
    const normalized = normalizeCode(code);
    const record = this.codes.get(normalized);
    if (!record) {
      throw new PairingError(404, "Pairing code not found.");
    }
    if (record.used) {
      throw new PairingError(409, "Pairing code has already been used.");
    }
    const now = this.nowFn();
    if (now >= record.expiresAtMs) {
      throw new PairingError(410, "Pairing code expired.");
    }
    if (record.managedDeviceId === controllerDeviceId) {
      throw new PairingError(400, "Cannot pair a device with itself.");
    }

    record.used = true;
    record.claimedByUid = uid;
    record.claimedByDeviceId = controllerDeviceId;
    record.claimedAtMs = now;

    const grantId = `${record.ownerUid}_${record.managedDeviceId}_${controllerDeviceId}`;
    const grant = {
      grantId,
      ownerUid: record.ownerUid,
      controllerUid: uid,
      managedDeviceId: record.managedDeviceId,
      managedDeviceName: record.managedDeviceName,
      controllerDeviceId,
      clientType,
      createdAtMs: now,
      active: true
    };
    this.grants.set(grantId, grant);
    return grant;
  }

  async canRelay({ uid, fromDeviceId, toDeviceId, peerUid }) {
    if (peerUid && uid === peerUid) {
      return true;
    }
    for (const grant of this.grants.values()) {
      if (!grant.active) continue;
      const forward =
        grant.controllerUid === uid &&
        grant.controllerDeviceId === fromDeviceId &&
        grant.managedDeviceId === toDeviceId;
      const reverse =
        grant.ownerUid === uid &&
        grant.managedDeviceId === fromDeviceId &&
        grant.controllerDeviceId === toDeviceId;
      if (forward || reverse) return true;
    }
    return false;
  }

  async revokeDevice({ uid, targetDeviceId }) {
    let revokedCount = 0;
    for (const grant of this.grants.values()) {
      if (
        grant.active &&
        (grant.ownerUid === uid || grant.controllerUid === uid) &&
        (grant.managedDeviceId === targetDeviceId || grant.controllerDeviceId === targetDeviceId)
      ) {
        grant.active = false;
        revokedCount++;
      }
    }
    return { revokedCount };
  }
}

/**
 * Production Firestore-backed pairing store using atomic transactions so codes are strictly single-use.
 */
export class FirestorePairingStore {
  constructor(db) {
    this.db = db;
  }

  async registerDevice({ uid, deviceId, deviceName, role, platform, fcmToken = null }) {
    const ref = this.db.collection("users").doc(uid).collection("devices").doc(deviceId);
    await ref.set(
      {
        deviceName,
        role,
        platform,
        fcmToken,
        updatedAt: new Date().toISOString()
      },
      { merge: true }
    );
  }

  async getDevice({ uid, deviceId }) {
    const snap = await this.db.collection("users").doc(uid).collection("devices").doc(deviceId).get();
    if (!snap.exists) return null;
    return { uid, deviceId, ...snap.data() };
  }

  async createCode({ uid, deviceId, deviceName, role, ttlSeconds }) {
    const code = generatePairingCode(8);
    const now = Date.now();
    const expiresAtMs = now + ttlSeconds * 1000;
    await this.db.collection("pairingCodes").doc(code).set({
      code,
      ownerUid: uid,
      managedDeviceId: deviceId,
      managedDeviceName: deviceName || "Android Device",
      role: role || "managed",
      createdAtMs: now,
      expiresAtMs,
      used: false
    });
    return {
      code,
      expiresAt: new Date(expiresAtMs).toISOString()
    };
  }

  async claimCode({ uid, code, controllerDeviceId, clientType }) {
    const normalized = normalizeCode(code);
    const codeRef = this.db.collection("pairingCodes").doc(normalized);

    return this.db.runTransaction(async (tx) => {
      const snap = await tx.get(codeRef);
      if (!snap.exists) {
        throw new PairingError(404, "Pairing code not found.");
      }
      const record = snap.data();
      if (record.used) {
        throw new PairingError(409, "Pairing code has already been used.");
      }
      const now = Date.now();
      if (now >= record.expiresAtMs) {
        throw new PairingError(410, "Pairing code expired.");
      }
      if (record.managedDeviceId === controllerDeviceId) {
        throw new PairingError(400, "Cannot pair a device with itself.");
      }

      tx.update(codeRef, {
        used: true,
        claimedByUid: uid,
        claimedByDeviceId: controllerDeviceId,
        claimedAtMs: now
      });

      const grantId = `${record.ownerUid}_${record.managedDeviceId}_${controllerDeviceId}`;
      const grant = {
        grantId,
        ownerUid: record.ownerUid,
        controllerUid: uid,
        managedDeviceId: record.managedDeviceId,
        managedDeviceName: record.managedDeviceName,
        controllerDeviceId,
        clientType,
        createdAtMs: now,
        active: true
      };
      tx.set(this.db.collection("pairingGrants").doc(grantId), grant);
      return grant;
    });
  }

  async canRelay({ uid, fromDeviceId, toDeviceId, peerUid }) {
    if (peerUid && uid === peerUid) {
      return true;
    }
    const forwardSnap = await this.db
      .collection("pairingGrants")
      .where("controllerUid", "==", uid)
      .where("controllerDeviceId", "==", fromDeviceId)
      .where("managedDeviceId", "==", toDeviceId)
      .where("active", "==", true)
      .limit(1)
      .get();

    if (!forwardSnap.empty) return true;

    const reverseSnap = await this.db
      .collection("pairingGrants")
      .where("ownerUid", "==", uid)
      .where("managedDeviceId", "==", fromDeviceId)
      .where("controllerDeviceId", "==", toDeviceId)
      .where("active", "==", true)
      .limit(1)
      .get();

    return !reverseSnap.empty;
  }

  async revokeDevice({ uid, targetDeviceId }) {
    let revokedCount = 0;
    const queries = [
      this.db
        .collection("pairingGrants")
        .where("ownerUid", "==", uid)
        .where("managedDeviceId", "==", targetDeviceId)
        .where("active", "==", true)
        .get(),
      this.db
        .collection("pairingGrants")
        .where("ownerUid", "==", uid)
        .where("controllerDeviceId", "==", targetDeviceId)
        .where("active", "==", true)
        .get(),
      this.db
        .collection("pairingGrants")
        .where("controllerUid", "==", uid)
        .where("managedDeviceId", "==", targetDeviceId)
        .where("active", "==", true)
        .get()
    ];

    const snaps = await Promise.all(queries);
    const batch = this.db.batch();
    const seen = new Set();
    for (const snap of snaps) {
      for (const doc of snap.docs) {
        if (seen.has(doc.id)) continue;
        seen.add(doc.id);
        batch.update(doc.ref, { active: false, revokedAtMs: Date.now() });
        revokedCount++;
      }
    }
    if (revokedCount > 0) {
      await batch.commit();
    }
    return { revokedCount };
  }
}
