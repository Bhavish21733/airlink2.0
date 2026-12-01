import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import { WebSocket } from "ws";
import { loadConfig } from "../src/config.js";
import { buildIceConfig } from "../src/turnCredentials.js";
import { InMemoryPairingStore, isControllerAllowedByManaged } from "../src/pairingService.js";
import { createSignalingServer } from "../src/server.js";

const TEST_TOKENS = {
  "tok-alice": { uid: "uid-alice", email: "alice@example.com" },
  "tok-bob": { uid: "uid-bob", email: "bob@example.com" }
};

function makeHarness({ nowFn = () => Date.now(), sendPushWake = null } = {}) {
  const config = loadConfig({
    PORT: "0",
    NODE_ENV: "test",
    STUN_URLS: "stun:stun.example.com:3478",
    TURN_URLS: "turn:turn.example.com:3478?transport=udp",
    TURN_SHARED_SECRET: "super-secret-turn-key",
    TURN_TTL_SECONDS: "600",
    PAIRING_TTL_SECONDS: "60",
    PAIRING_MAX_ATTEMPTS: "3",
    PAIRING_WINDOW_MS: "60000",
    AUTH_TIMEOUT_MS: "300",
    HEARTBEAT_INTERVAL_MS: "60000"
  });

  const pairingStore = new InMemoryPairingStore({ nowFn });

  async function verifyIdToken(token) {
    const user = TEST_TOKENS[token];
    if (!user) throw new Error("Invalid token");
    return user;
  }

  const instance = createSignalingServer({
    config,
    verifyIdToken,
    pairingStore,
    sendPushWake,
    nowFn
  });

  return { config, pairingStore, instance };
}

function openWs(url) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    const queue = [];
    const waiters = [];

    ws.on("message", (data) => {
      const parsed = JSON.parse(data.toString("utf8"));
      if (waiters.length > 0) {
        waiters.shift()(parsed);
      } else {
        queue.push(parsed);
      }
    });

    ws.nextMessage = (timeoutMs = 2000) => {
      if (queue.length > 0) return Promise.resolve(queue.shift());
      return new Promise((res, rej) => {
        const timer = setTimeout(() => rej(new Error("WS message timeout")), timeoutMs);
        waiters.push((msg) => {
          clearTimeout(timer);
          res(msg);
        });
      });
    };

    ws.once("open", () => resolve(ws));
    ws.once("error", reject);
  });
}

test("TURN credentials use short-lived HMAC-SHA1 compatible with coturn", () => {
  const nowMs = 1_700_000_000_000;
  const result = buildIceConfig({
    uid: "uid-alice",
    stunUrls: ["stun:stun.example.com:3478"],
    turnUrls: ["turn:turn.example.com:3478?transport=udp"],
    turnSharedSecret: "test-secret",
    ttlSeconds: 900,
    nowMs
  });

  assert.equal(result.iceServers.length, 2);
  const turn = result.iceServers[1];
  const expectedExpiry = Math.floor(nowMs / 1000) + 900;
  assert.equal(turn.username, `${expectedExpiry}:uid-alice`);

  const expectedCred = crypto
    .createHmac("sha1", "test-secret")
    .update(turn.username)
    .digest("base64");
  assert.equal(turn.credential, expectedCred);
});

test("HTTP /healthz and authenticated /api/ice-config enforce auth", async (t) => {
  const { instance } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());

  const healthRes = await fetch(`http://127.0.0.1:${port}/healthz`);
  assert.equal(healthRes.status, 200);

  const unauthIce = await fetch(`http://127.0.0.1:${port}/api/ice-config`);
  assert.equal(unauthIce.status, 401);

  const authIce = await fetch(`http://127.0.0.1:${port}/api/ice-config`, {
    headers: { Authorization: "Bearer tok-alice" }
  });
  assert.equal(authIce.status, 200);
  const iceBody = await authIce.json();
  assert.equal(iceBody.iceServers.length, 2);
  assert.match(iceBody.iceServers[1].username, /:uid-alice$/);
});

test("Pairing codes are single-use, time-limited, and rate-limited against brute force", async (t) => {
  let fakeNow = 1_700_000_000_000;
  const { instance } = makeHarness({ nowFn: () => fakeNow });
  const port = await instance.listen(0);
  t.after(() => instance.close());

  const base = `http://127.0.0.1:${port}`;

  // Alice creates a pairing code for her managed Android phone
  const createRes = await fetch(`${base}/api/pairing/create`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-alice",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      deviceId: "android-managed-1",
      deviceName: "Pixel 8",
      role: "managed"
    })
  });
  assert.equal(createRes.status, 201);
  const { code } = await createRes.json();
  assert.equal(code.length, 8);

  // Claim succeeds once
  const claim1 = await fetch(`${base}/api/pairing/claim`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-bob",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      code,
      controllerDeviceId: "web-browser-1",
      clientType: "web"
    })
  });
  assert.equal(claim1.status, 200);

  // Second claim of the same code is rejected (single-use -> 409)
  const claim2 = await fetch(`${base}/api/pairing/claim`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-bob",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      code,
      controllerDeviceId: "web-browser-2",
      clientType: "web"
    })
  });
  assert.equal(claim2.status, 409);

  // Third claim attempt succeeds in reaching handler (404 wrong code),
  // then 4th attempt hits rate limit (429; PAIRING_MAX_ATTEMPTS=3 in test harness)
  const claim3 = await fetch(`${base}/api/pairing/claim`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-bob",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      code: "BADCODE1",
      controllerDeviceId: "web-browser-2",
      clientType: "web"
    })
  });
  assert.equal(claim3.status, 404);

  const claim4 = await fetch(`${base}/api/pairing/claim`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-bob",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      code: "BADCODE2",
      controllerDeviceId: "web-browser-2",
      clientType: "web"
    })
  });
  assert.equal(claim4.status, 429);

  // Test expiration (create new code, advance clock past 60s TTL, Alice claims -> 410)
  const createExpRes = await fetch(`${base}/api/pairing/create`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-alice",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ deviceId: "android-managed-1", role: "managed" })
  });
  const expData = await createExpRes.json();
  fakeNow += 61_000;

  const expiredClaim = await fetch(`${base}/api/pairing/claim`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-alice",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      code: expData.code,
      controllerDeviceId: "web-alice-1",
      clientType: "web"
    })
  });
  assert.equal(expiredClaim.status, 410);
});

test("Unauthenticated WebSocket closes on invalid auth or timeout", async (t) => {
  const { instance } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());

  const ws1 = await openWs(`ws://127.0.0.1:${port}`);
  ws1.send(JSON.stringify({ type: "offer", toDeviceId: "x" }));
  const errMsg = await ws1.nextMessage();
  assert.equal(errMsg.type, "error");
  assert.equal(errMsg.code, 4401);

  const ws2 = await openWs(`ws://127.0.0.1:${port}`);
  const timeoutMsg = await ws2.nextMessage(1500);
  assert.equal(timeoutMsg.type, "error");
  assert.equal(timeoutMsg.code, 4401);
});

test("PC Browser <-> Managed Android signaling relays SDP/ICE, blocks cross-user hijack, and notifies on disconnect", async (t) => {
  const { instance, pairingStore } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());

  const wsUrl = `ws://127.0.0.1:${port}`;

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "alice-phone",
    deviceName: "Alice Pixel",
    role: "managed",
    platform: "android"
  });
  await pairingStore.registerDevice({
    uid: "uid-bob",
    deviceId: "bob-browser",
    deviceName: "Bob Chrome",
    role: "controller",
    platform: "web"
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "alice-browser",
    deviceName: "Chrome Desktop",
    role: "controller",
    platform: "web"
  });

  // 1. Managed Android phone connects
  const phone = await openWs(wsUrl);
  phone.send(
    JSON.stringify({
      type: "auth",
      token: "tok-alice",
      deviceId: "alice-phone",
      clientType: "android",
      role: "managed",
      deviceName: "Alice Pixel"
    })
  );
  const phoneAuth = await phone.nextMessage();
  assert.equal(phoneAuth.type, "auth-ok");
  assert.equal(phoneAuth.iceConfig.iceServers.length, 2);

  // 2. Bob cannot hijack Alice's deviceId
  const hijacker = await openWs(wsUrl);
  hijacker.send(
    JSON.stringify({
      type: "auth",
      token: "tok-bob",
      deviceId: "alice-phone",
      clientType: "web",
      role: "controller"
    })
  );
  const hijackErr = await hijacker.nextMessage();
  assert.equal(hijackErr.type, "error");
  assert.equal(hijackErr.code, 4403);

  // 3. Bob with his own deviceId cannot relay to Alice's phone without pairing grant
  const bobWeb = await openWs(wsUrl);
  bobWeb.send(
    JSON.stringify({
      type: "auth",
      token: "tok-bob",
      deviceId: "bob-browser",
      clientType: "web",
      role: "controller"
    })
  );
  await bobWeb.nextMessage();

  bobWeb.send(
    JSON.stringify({
      type: "session-request",
      toDeviceId: "alice-phone"
    })
  );
  const relayErr = await bobWeb.nextMessage();
  assert.equal(relayErr.type, "error");
  assert.equal(relayErr.code, 4403);

  // 4. Alice's PC browser connects and discovers Alice's phone
  const aliceWeb = await openWs(wsUrl);
  aliceWeb.send(
    JSON.stringify({
      type: "auth",
      token: "tok-alice",
      deviceId: "alice-browser",
      clientType: "web",
      role: "controller",
      deviceName: "Chrome Desktop"
    })
  );
  const webAuth = await aliceWeb.nextMessage();
  assert.equal(webAuth.type, "auth-ok");

  aliceWeb.send(JSON.stringify({ type: "list-online-peers" }));
  const peersMsg = await aliceWeb.nextMessage();
  assert.equal(peersMsg.type, "online-peers");
  assert.equal(peersMsg.peers.length, 1);
  assert.equal(peersMsg.peers[0].deviceId, "alice-phone");

  // 5. Full signaling flow: session-request -> session-accept -> offer -> answer -> ice-candidate
  aliceWeb.send(JSON.stringify({ type: "session-request", toDeviceId: "alice-phone" }));
  const reqAtPhone = await phone.nextMessage();
  assert.equal(reqAtPhone.type, "session-request");
  assert.equal(reqAtPhone.fromDeviceId, "alice-browser");
  assert.equal(reqAtPhone.fromClientType, "web");
  assert.ok(reqAtPhone.sessionId);

  phone.send(JSON.stringify({
    type: "session-accept",
    toDeviceId: "alice-browser",
    sessionId: reqAtPhone.sessionId
  }));
  const accAtWeb = await aliceWeb.nextMessage();
  assert.equal(accAtWeb.type, "session-accept");
  assert.equal(accAtWeb.sessionId, reqAtPhone.sessionId);

  aliceWeb.send(JSON.stringify({
    type: "offer",
    toDeviceId: "alice-phone",
    sessionId: reqAtPhone.sessionId,
    sdp: "fake-offer-sdp"
  }));
  const offerAtPhone = await phone.nextMessage();
  assert.equal(offerAtPhone.sdp, "fake-offer-sdp");
  assert.equal(offerAtPhone.sessionId, reqAtPhone.sessionId);

  phone.send(JSON.stringify({
    type: "answer",
    toDeviceId: "alice-browser",
    sessionId: reqAtPhone.sessionId,
    sdp: "fake-answer-sdp"
  }));
  const ansAtWeb = await aliceWeb.nextMessage();
  assert.equal(ansAtWeb.sdp, "fake-answer-sdp");

  aliceWeb.send(
    JSON.stringify({
      type: "ice-candidate",
      toDeviceId: "alice-phone",
      sessionId: reqAtPhone.sessionId,
      candidate: { candidate: "candidate:1 1 udp 2130706431 1.2.3.4 5000 typ srflx" }
    })
  );
  const iceAtPhone = await phone.nextMessage();
  assert.equal(iceAtPhone.type, "ice-candidate");

  // 5b. Clean 'bye' relays to target device and ends link
  aliceWeb.send(JSON.stringify({
    type: "bye",
    toDeviceId: "alice-phone",
    sessionId: reqAtPhone.sessionId
  }));
  const byeAtPhone = await phone.nextMessage();
  assert.equal(byeAtPhone.type, "bye");

  // Re-establish session link, then drop managed phone to verify peer-offline notification
  aliceWeb.send(JSON.stringify({ type: "session-request", toDeviceId: "alice-phone" }));
  const req2 = await phone.nextMessage();
  phone.send(JSON.stringify({ type: "session-accept", toDeviceId: "alice-browser", sessionId: req2.sessionId }));
  await aliceWeb.nextMessage();

  // 6. Managed phone disconnects -> browser receives peer-offline for reconnection/UI state
  phone.close();
  const offlineNotice = await aliceWeb.nextMessage();
  assert.equal(offlineNotice.type, "peer-offline");
  assert.equal(offlineNotice.deviceId, "alice-phone");

  aliceWeb.close();
  bobWeb.close();
});

test("Android-to-Android controller uses the exact same protocol and wake API reports best-effort", async (t) => {
  let wakeCalls = 0;
  const { instance, pairingStore } = makeHarness({
    sendPushWake: async () => {
      wakeCalls++;
      return { sent: true };
    }
  });
  const port = await instance.listen(0);
  t.after(() => instance.close());

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "managed-android-2",
    deviceName: "Samsung A54",
    role: "managed",
    platform: "android",
    fcmToken: "fcm-token-123"
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "parent-android-1",
    deviceName: "Pixel Parent",
    role: "controller",
    platform: "android"
  });

  const wakeRes = await fetch(`http://127.0.0.1:${port}/api/devices/wake`, {
    method: "POST",
    headers: {
      Authorization: "Bearer tok-alice",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      fromDeviceId: "parent-android-1",
      targetDeviceId: "managed-android-2"
    })
  });
  assert.equal(wakeRes.status, 200);
  const wakeBody = await wakeRes.json();
  assert.equal(wakeBody.sent, true);
  assert.equal(wakeBody.bestEffort, true);
  assert.equal(wakeCalls, 1);

  const wsUrl = `ws://127.0.0.1:${port}`;
  const managed = await openWs(wsUrl);
  const parent = await openWs(wsUrl);

  managed.send(
    JSON.stringify({
      type: "auth",
      token: "tok-alice",
      deviceId: "managed-android-2",
      clientType: "android",
      role: "managed"
    })
  );
  parent.send(
    JSON.stringify({
      type: "auth",
      token: "tok-alice",
      deviceId: "parent-android-1",
      clientType: "android",
      role: "controller"
    })
  );
  await managed.nextMessage();
  await parent.nextMessage();

  parent.send(JSON.stringify({ type: "session-request", toDeviceId: "managed-android-2" }));
  const req = await managed.nextMessage();
  assert.equal(req.fromClientType, "android");
  assert.equal(req.fromRole, "controller");

  managed.close();
  parent.close();
});

test("Revoking device access cancels grants, closes live session, and blocks relay; billing verify reports missing Play credentials", async (t) => {
  const { instance, pairingStore } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());
  const base = `http://127.0.0.1:${port}`;

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "alice-managed-9",
    deviceName: "Alice Managed",
    role: "managed",
    platform: "android"
  });
  await pairingStore.registerDevice({
    uid: "uid-bob",
    deviceId: "bob-web-9",
    deviceName: "Bob Web",
    role: "controller",
    platform: "web"
  });

  const createRes = await fetch(`${base}/api/pairing/create`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ deviceId: "alice-managed-9", role: "managed" })
  });
  const { code } = await createRes.json();

  const claimRes = await fetch(`${base}/api/pairing/claim`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-bob", "Content-Type": "application/json" },
    body: JSON.stringify({ code, controllerDeviceId: "bob-web-9", clientType: "web" })
  });
  assert.equal(claimRes.status, 200);

  const bobWs = await openWs(`ws://127.0.0.1:${port}`);
  bobWs.send(JSON.stringify({
    type: "auth",
    token: "tok-bob",
    deviceId: "bob-web-9",
    clientType: "web",
    role: "controller"
  }));
  await bobWs.nextMessage();

  // Alice revokes Bob's controller device
  const revokeRes = await fetch(`${base}/api/pairing/revoke`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ targetDeviceId: "bob-web-9" })
  });
  assert.equal(revokeRes.status, 200);
  const revokeData = await revokeRes.json();
  assert.equal(revokeData.revokedCount, 1);

  const revokedMsg = await bobWs.nextMessage();
  assert.equal(revokedMsg.type, "session-revoked");

  const stillAllowed = await pairingStore.canRelay({
    uid: "uid-bob",
    fromDeviceId: "bob-web-9",
    toDeviceId: "alice-managed-9",
    peerUid: "uid-alice"
  });
  assert.equal(stillAllowed, false);

  const billRes = await fetch(`${base}/api/billing/verify`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ purchaseToken: "tok-sub", productId: "airlink_pro_monthly" })
  });
  assert.equal(billRes.status, 501);
});

test("Hardened device registration, role checks, session state machine, and same-UID revocation enforcement", async (t) => {
  let wakeCount = 0;
  const { instance, pairingStore } = makeHarness({
    sendPushWake: async () => {
      wakeCount++;
      return { sent: true };
    }
  });
  const port = await instance.listen(0);
  t.after(() => instance.close());
  const base = `http://127.0.0.1:${port}`;
  const wsUrl = `ws://127.0.0.1:${port}`;

  // 1. Unregistered device cannot authenticate on WebSocket
  const unregWs = await openWs(wsUrl);
  unregWs.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "rogue-unregistered",
    clientType: "android",
    role: "controller"
  }));
  const unregErr = await unregWs.nextMessage();
  assert.equal(unregErr.type, "error");
  assert.equal(unregErr.code, 4403);

  // Register managed device and two controllers under same UID
  const regManaged = await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "child-1",
      deviceName: "Child Phone",
      role: "managed",
      platform: "android",
      fcmToken: "fcm-child-1",
      allowedControllerIds: ["parent-1"]
    })
  });
  assert.equal(regManaged.status, 200);

  await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "parent-1",
      deviceName: "Parent Phone",
      role: "controller",
      platform: "android"
    })
  });

  await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "parent-blocked",
      deviceName: "Unapproved Parent",
      role: "controller",
      platform: "android"
    })
  });

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "child-2",
    deviceName: "Second Child",
    role: "managed",
    platform: "android"
  });

  // 2. Conflicting role claim on WS auth is rejected
  const roleConflictWs = await openWs(wsUrl);
  roleConflictWs.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "parent-1",
    clientType: "android",
    role: "managed"
  }));
  const conflictErr = await roleConflictWs.nextMessage();
  assert.equal(conflictErr.type, "error");
  assert.equal(conflictErr.code, 4403);

  // Connect valid sockets
  const child1Ws = await openWs(wsUrl);
  const child2Ws = await openWs(wsUrl);
  const parent1Ws = await openWs(wsUrl);
  const parentBlockedWs = await openWs(wsUrl);

  child1Ws.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "child-1", clientType: "android", role: "managed" }));
  child2Ws.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "child-2", clientType: "android", role: "managed" }));
  parent1Ws.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "parent-1", clientType: "android", role: "controller" }));
  parentBlockedWs.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "parent-blocked", clientType: "android", role: "controller" }));

  await child1Ws.nextMessage();
  await child2Ws.nextMessage();
  await parent1Ws.nextMessage();
  await parentBlockedWs.nextMessage();

  // 3. Same-UID controller NOT in allowedControllerIds cannot discover, wake, or connect to child-1
  parentBlockedWs.send(JSON.stringify({ type: "session-request", toDeviceId: "child-1" }));
  const blockedReqErr = await parentBlockedWs.nextMessage();
  assert.equal(blockedReqErr.type, "error");
  assert.equal(blockedReqErr.code, 4403);

  const wakeBlocked = await fetch(`${base}/api/devices/wake`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ fromDeviceId: "parent-blocked", targetDeviceId: "child-1" })
  });
  assert.equal(wakeBlocked.status, 403);
  assert.equal(wakeCount, 0);

  // 4. Same-role managed -> managed session-request is blocked
  child1Ws.send(JSON.stringify({ type: "session-request", toDeviceId: "child-2" }));
  const sameRoleErr = await child1Ws.nextMessage();
  assert.equal(sameRoleErr.type, "error");
  assert.equal(sameRoleErr.code, 4403);

  // 5. Offer before session-request / session-accept is rejected (4403)
  parent1Ws.send(JSON.stringify({ type: "offer", toDeviceId: "child-1", sdp: "premature-sdp" }));
  const preOfferErr = await parent1Ws.nextMessage();
  assert.equal(preOfferErr.type, "error");
  assert.equal(preOfferErr.code, 4403);

  // 6. Controller sends session-request, offer while still pending is STILL rejected until managed accepts
  parent1Ws.send(JSON.stringify({ type: "session-request", toDeviceId: "child-1" }));
  const reqMsg = await child1Ws.nextMessage();
  assert.equal(reqMsg.type, "session-request");
  assert.ok(reqMsg.sessionId);

  parent1Ws.send(JSON.stringify({ type: "offer", toDeviceId: "child-1", sessionId: reqMsg.sessionId, sdp: "still-pending" }));
  const pendingOfferErr = await parent1Ws.nextMessage();
  assert.equal(pendingOfferErr.type, "error");
  assert.equal(pendingOfferErr.code, 4403);

  // 7. Managed accepts -> stale/mismatched sessionId is rejected; matching sessionId relays offer
  child1Ws.send(JSON.stringify({ type: "session-accept", toDeviceId: "parent-1", sessionId: reqMsg.sessionId }));
  const accMsg = await parent1Ws.nextMessage();
  assert.equal(accMsg.sessionId, reqMsg.sessionId);

  parent1Ws.send(JSON.stringify({ type: "offer", toDeviceId: "child-1", sessionId: "stale-session-id", sdp: "bad" }));
  const staleErr = await parent1Ws.nextMessage();
  assert.equal(staleErr.type, "error");
  assert.equal(staleErr.code, 4403);

  parent1Ws.send(JSON.stringify({ type: "offer", toDeviceId: "child-1", sessionId: reqMsg.sessionId, sdp: "valid-sdp" }));
  const validOffer = await child1Ws.nextMessage();
  assert.equal(validOffer.sdp, "valid-sdp");

  // 8. Same-UID device revocation blocks subsequent WS auth even if re-registered without explicitRestore
  const revokeSameUid = await fetch(`${base}/api/pairing/revoke`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ targetDeviceId: "parent-1" })
  });
  assert.equal(revokeSameUid.status, 200);
  const p1Revoked = await parent1Ws.nextMessage();
  assert.equal(p1Revoked.type, "session-revoked");

  await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "parent-1",
      deviceName: "Parent Phone",
      role: "controller",
      platform: "android"
    })
  });
  const reconnectRevoked = await openWs(wsUrl);
  reconnectRevoked.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "parent-1", clientType: "android", role: "controller" }));
  const revAuthErr = await reconnectRevoked.nextMessage();
  assert.equal(revAuthErr.type, "error");
  assert.equal(revAuthErr.code, 4403);

  child1Ws.close();
  child2Ws.close();
  parentBlockedWs.close();
});

test("Same-account child reconnect restores online presence and re-establishes session", async (t) => {
  const { instance, pairingStore } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());
  const wsUrl = `ws://127.0.0.1:${port}`;

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "parent-main",
    deviceName: "Parent Phone",
    role: "controller",
    platform: "android",
    explicitRestore: true
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "child-main",
    deviceName: "Child Phone",
    role: "managed",
    platform: "android",
    explicitRestore: true
  });

  const parent = await openWs(wsUrl);
  parent.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "parent-main", clientType: "android", role: "controller" }));
  assert.equal((await parent.nextMessage()).type, "auth-ok");

  let child = await openWs(wsUrl);
  child.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "child-main", clientType: "android", role: "managed" }));
  assert.equal((await child.nextMessage()).type, "auth-ok");

  parent.send(JSON.stringify({ type: "list-online-peers" }));
  let peers = await parent.nextMessage();
  assert.equal(peers.peers.length, 1);
  assert.equal(peers.peers[0].deviceId, "child-main");

  // Establish initial session so active peer link tracks disconnect cleanly
  parent.send(JSON.stringify({ type: "session-request", toDeviceId: "child-main" }));
  const firstReq = await child.nextMessage();
  assert.equal(firstReq.type, "session-request");
  assert.ok(firstReq.sessionId);

  child.send(JSON.stringify({ type: "session-accept", toDeviceId: "parent-main", sessionId: firstReq.sessionId }));
  const firstAcc = await parent.nextMessage();
  assert.equal(firstAcc.type, "session-accept");
  assert.equal(firstAcc.sessionId, firstReq.sessionId);

  // Simulate child disconnect (network drop / app restart) -> parent observes peer-offline
  child.close();
  const offlineNotice = await parent.nextMessage();
  assert.equal(offlineNotice.type, "peer-offline");
  assert.equal(offlineNotice.deviceId, "child-main");

  // Child reconnects with same permanent deviceId
  child = await openWs(wsUrl);
  child.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "child-main", clientType: "android", role: "managed" }));
  const reauth = await child.nextMessage();
  assert.equal(reauth.type, "auth-ok");

  parent.send(JSON.stringify({ type: "list-online-peers" }));
  peers = await parent.nextMessage();
  assert.equal(peers.peers.length, 1);
  assert.equal(peers.peers[0].deviceId, "child-main");

  // Fresh session request -> accept works cleanly after reconnect with new sessionId
  parent.send(JSON.stringify({ type: "session-request", toDeviceId: "child-main" }));
  const req = await child.nextMessage();
  assert.equal(req.type, "session-request");
  assert.ok(req.sessionId);
  assert.notEqual(req.sessionId, firstReq.sessionId);

  child.send(JSON.stringify({ type: "session-accept", toDeviceId: "parent-main", sessionId: req.sessionId }));
  const acc = await parent.nextMessage();
  assert.equal(acc.type, "session-accept");
  assert.equal(acc.sessionId, req.sessionId);

  parent.close();
  child.close();
});

test("Managed device controller restriction handles unrestricted, empty allowlist fail-closed, exact allowlist, and revoked states", async (t) => {
  // Pure unit checks for isControllerAllowedByManaged across all cases
  assert.equal(
    isControllerAllowedByManaged(
      { role: "managed", revoked: false, restrictAllowedControllers: false, allowedControllerIds: ["other"] },
      "parent-any"
    ),
    true
  );
  assert.equal(
    isControllerAllowedByManaged(
      { role: "managed", revoked: false, restrictAllowedControllers: true, allowedControllerIds: [] },
      "parent-any"
    ),
    false
  );
  assert.equal(
    isControllerAllowedByManaged(
      { role: "managed", revoked: false, restrictAllowedControllers: true, allowedControllerIds: ["parent-allowed"] },
      "parent-allowed"
    ),
    true
  );
  assert.equal(
    isControllerAllowedByManaged(
      { role: "managed", revoked: false, restrictAllowedControllers: true, allowedControllerIds: ["parent-allowed"] },
      "parent-other"
    ),
    false
  );
  assert.equal(
    isControllerAllowedByManaged(
      {
        role: "managed",
        revoked: false,
        restrictAllowedControllers: false,
        revokedControllerIds: ["parent-revoked"]
      },
      "parent-revoked"
    ),
    false
  );
  assert.equal(
    isControllerAllowedByManaged(
      { role: "managed", revoked: true, restrictAllowedControllers: false, allowedControllerIds: ["parent-allowed"] },
      "parent-allowed"
    ),
    false
  );

  // Full HTTP + WS integration verification across all cases
  const { instance, pairingStore } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());
  const base = `http://127.0.0.1:${port}`;
  const wsUrl = `ws://127.0.0.1:${port}`;

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "parent-allowed",
    deviceName: "Parent Allowed",
    role: "controller",
    platform: "android",
    explicitRestore: true
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "parent-other",
    deviceName: "Parent Other",
    role: "controller",
    platform: "android",
    explicitRestore: true
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "child-strict",
    deviceName: "Child Strict",
    role: "managed",
    platform: "android",
    explicitRestore: true
  });

  const pAllowed = await openWs(wsUrl);
  pAllowed.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "parent-allowed", clientType: "android", role: "controller" }));
  assert.equal((await pAllowed.nextMessage()).type, "auth-ok");

  const pOther = await openWs(wsUrl);
  pOther.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "parent-other", clientType: "android", role: "controller" }));
  assert.equal((await pOther.nextMessage()).type, "auth-ok");

  const cStrict = await openWs(wsUrl);
  cStrict.send(JSON.stringify({ type: "auth", token: "tok-alice", deviceId: "child-strict", clientType: "android", role: "managed" }));
  assert.equal((await cStrict.nextMessage()).type, "auth-ok");

  // Case 1: restrictAllowedControllers = true with EMPTY allowedControllerIds -> DENY ALL
  const regEmptyStrict = await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "child-strict",
      deviceName: "Child Strict",
      role: "managed",
      platform: "android",
      restrictAllowedControllers: true,
      allowedControllerIds: []
    })
  });
  assert.equal(regEmptyStrict.status, 200);

  pAllowed.send(JSON.stringify({ type: "session-request", toDeviceId: "child-strict" }));
  const emptyErr1 = await pAllowed.nextMessage();
  assert.equal(emptyErr1.type, "error");
  assert.equal(emptyErr1.code, 4403);

  pOther.send(JSON.stringify({ type: "session-request", toDeviceId: "child-strict" }));
  const emptyErr2 = await pOther.nextMessage();
  assert.equal(emptyErr2.type, "error");
  assert.equal(emptyErr2.code, 4403);

  // Case 2: restrictAllowedControllers = true with matching controller -> allow ONLY parent-allowed
  await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "child-strict",
      deviceName: "Child Strict",
      role: "managed",
      platform: "android",
      restrictAllowedControllers: true,
      allowedControllerIds: ["parent-allowed"]
    })
  });

  pOther.send(JSON.stringify({ type: "session-request", toDeviceId: "child-strict" }));
  assert.equal((await pOther.nextMessage()).code, 4403);

  pAllowed.send(JSON.stringify({ type: "session-request", toDeviceId: "child-strict" }));
  const allowedReq = await cStrict.nextMessage();
  assert.equal(allowedReq.type, "session-request");
  assert.equal(allowedReq.fromDeviceId, "parent-allowed");

  // Case 3: restrictAllowedControllers = false -> retains same-account default multi-device usability
  await fetch(`${base}/api/devices/register`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({
      deviceId: "child-strict",
      deviceName: "Child Strict",
      role: "managed",
      platform: "android",
      restrictAllowedControllers: false,
      allowedControllerIds: ["parent-allowed"]
    })
  });

  pOther.send(JSON.stringify({ type: "session-request", toDeviceId: "child-strict" }));
  const unresReq = await cStrict.nextMessage();
  assert.equal(unresReq.type, "session-request");
  assert.equal(unresReq.fromDeviceId, "parent-other");

  // Case 4a: Revoked controller -> always denied even when unrestricted
  await fetch(`${base}/api/pairing/revoke`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ targetDeviceId: "parent-other" })
  });
  assert.equal((await pOther.nextMessage()).type, "session-revoked");
  assert.equal(
    await pairingStore.canRelay({ uid: "uid-alice", fromDeviceId: "parent-other", toDeviceId: "child-strict", peerUid: "uid-alice" }),
    false
  );

  // Case 4b: Revoked managed device -> always denied for allowed controller too
  await fetch(`${base}/api/pairing/revoke`, {
    method: "POST",
    headers: { Authorization: "Bearer tok-alice", "Content-Type": "application/json" },
    body: JSON.stringify({ targetDeviceId: "child-strict" })
  });
  assert.equal((await cStrict.nextMessage()).type, "session-revoked");
  assert.equal(
    await pairingStore.canRelay({ uid: "uid-alice", fromDeviceId: "parent-allowed", toDeviceId: "child-strict", peerUid: "uid-alice" }),
    false
  );

  pAllowed.close();
});

test("Presence events notify opted-in controllers on peer-online, suppress stale offline on socket supersede, and distinguish target_not_connected", async (t) => {
  const { instance, pairingStore } = makeHarness();
  const port = await instance.listen(0);
  const wsUrl = `ws://127.0.0.1:${port}/ws`;
  t.after(() => instance.close());

  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "parent-presence",
    deviceName: "Parent Presence",
    role: "controller",
    platform: "android",
    explicitRestore: true
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "child-wake",
    deviceName: "Child Wake",
    role: "managed",
    platform: "android",
    explicitRestore: true
  });

  const parent = await openWs(wsUrl);
  parent.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "parent-presence",
    clientType: "android",
    role: "controller",
    supportsPresenceEvents: true
  }));
  const parentAuth = await parent.nextMessage();
  assert.equal(parentAuth.type, "auth-ok");
  assert.ok(parentAuth.presenceEpoch >= 1);

  // Sending session-request while child isn't connected returns target_not_connected
  parent.send(JSON.stringify({ type: "session-request", toDeviceId: "child-wake" }));
  const notYet = await parent.nextMessage();
  assert.equal(notYet.type, "peer-offline");
  assert.equal(notYet.deviceId, "child-wake");
  assert.equal(notYet.reason, "target_not_connected");

  // Child connects -> opted-in Parent receives peer-online immediately with epoch & heartbeat
  let child1 = await openWs(wsUrl);
  child1.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "child-wake",
    clientType: "android",
    role: "managed",
    supportsPresenceEvents: true
  }));
  const child1Auth = await child1.nextMessage();
  assert.equal(child1Auth.type, "auth-ok");

  const onlinePush = await parent.nextMessage();
  assert.equal(onlinePush.type, "peer-online");
  assert.equal(onlinePush.deviceId, "child-wake");
  assert.ok(onlinePush.presenceEpoch >= 1);
  assert.ok(onlinePush.lastHeartbeatAtMs > 0);

  // Establish active peer session link
  parent.send(JSON.stringify({ type: "session-request", toDeviceId: "child-wake" }));
  const req = await child1.nextMessage();
  assert.equal(req.type, "session-request");
  child1.send(JSON.stringify({ type: "session-accept", toDeviceId: "parent-presence", sessionId: req.sessionId }));
  assert.equal((await parent.nextMessage()).type, "session-accept");

  // Child opens a fresh replacement socket (e.g. Wi-Fi -> Cellular switch) without dropping cleanly first
  const child2 = await openWs(wsUrl);
  child2.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "child-wake",
    clientType: "android",
    role: "managed",
    supportsPresenceEvents: true
  }));
  const child2Auth = await child2.nextMessage();
  assert.equal(child2Auth.type, "auth-ok");
  assert.ok(child2Auth.presenceEpoch > child1Auth.presenceEpoch);

  // Parent receives updated peer-online with higher epoch, and MUST NOT receive a false peer-offline from superseded child1 close
  const onlinePush2 = await parent.nextMessage();
  assert.equal(onlinePush2.type, "peer-online");
  assert.equal(onlinePush2.presenceEpoch, child2Auth.presenceEpoch);

  // Query online-peers immediately; any stale peer-offline from superseded child1 would appear before online-peers
  parent.send(JSON.stringify({ type: "list-online-peers" }));
  const peersAfterSwitch = await parent.nextMessage();
  assert.equal(peersAfterSwitch.type, "online-peers");
  assert.equal(peersAfterSwitch.peers.length, 1);
  assert.equal(peersAfterSwitch.peers[0].presenceEpoch, child2Auth.presenceEpoch);

  // Explicit close of active child2 emits peer-offline with socket_closed reason and epoch
  child2.close();
  const offlinePush = await parent.nextMessage();
  assert.equal(offlinePush.type, "peer-offline");
  assert.equal(offlinePush.deviceId, "child-wake");
  assert.equal(offlinePush.reason, "socket_closed");
  assert.equal(offlinePush.presenceEpoch, child2Auth.presenceEpoch);

  parent.close();
});

test("Heartbeat timeout terminates unresponsive socket with heartbeat_timeout reason", async (t) => {
  const config = loadConfig({
    PORT: "0",
    NODE_ENV: "test",
    AUTH_TIMEOUT_MS: "500",
    HEARTBEAT_INTERVAL_MS: "40",
    HEARTBEAT_TIMEOUT_MS: "90"
  });
  const pairingStore = new InMemoryPairingStore();
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "parent-hb",
    deviceName: "Parent HB",
    role: "controller",
    platform: "android",
    explicitRestore: true
  });
  await pairingStore.registerDevice({
    uid: "uid-alice",
    deviceId: "child-hb",
    deviceName: "Child HB",
    role: "managed",
    platform: "android",
    explicitRestore: true
  });
  const instance = createSignalingServer({
    config,
    verifyIdToken: async (tok) => TEST_TOKENS[tok],
    pairingStore
  });
  const port = await instance.listen(0);
  const wsUrl = `ws://127.0.0.1:${port}/ws`;
  t.after(() => instance.close());

  const parent = await openWs(wsUrl);
  parent.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "parent-hb",
    clientType: "android",
    role: "controller",
    supportsPresenceEvents: true
  }));
  assert.equal((await parent.nextMessage()).type, "auth-ok");

  const child = await openWs(wsUrl);
  child.send(JSON.stringify({
    type: "auth",
    token: "tok-alice",
    deviceId: "child-hb",
    clientType: "android",
    role: "managed"
  }));
  assert.equal((await child.nextMessage()).type, "auth-ok");
  assert.equal((await parent.nextMessage()).type, "peer-online");

  // Silence pong responses on child so ws heartbeat expires
  child.pong = () => {};
  child._sender.pong = () => {};

  const expiredNotice = await parent.nextMessage(1500);
  assert.equal(expiredNotice.type, "peer-offline");
  assert.equal(expiredNotice.deviceId, "child-hb");
  assert.equal(expiredNotice.reason, "heartbeat_timeout");

  parent.close();
});
