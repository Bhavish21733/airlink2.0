import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import { WebSocket } from "ws";
import { loadConfig } from "../src/config.js";
import { buildIceConfig } from "../src/turnCredentials.js";
import { InMemoryPairingStore } from "../src/pairingService.js";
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
  const { instance } = makeHarness();
  const port = await instance.listen(0);
  t.after(() => instance.close());

  const wsUrl = `ws://127.0.0.1:${port}`;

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

  phone.send(JSON.stringify({ type: "session-accept", toDeviceId: "alice-browser" }));
  const accAtWeb = await aliceWeb.nextMessage();
  assert.equal(accAtWeb.type, "session-accept");

  aliceWeb.send(JSON.stringify({ type: "offer", toDeviceId: "alice-phone", sdp: "fake-offer-sdp" }));
  const offerAtPhone = await phone.nextMessage();
  assert.equal(offerAtPhone.sdp, "fake-offer-sdp");

  phone.send(JSON.stringify({ type: "answer", toDeviceId: "alice-browser", sdp: "fake-answer-sdp" }));
  const ansAtWeb = await aliceWeb.nextMessage();
  assert.equal(ansAtWeb.sdp, "fake-answer-sdp");

  aliceWeb.send(
    JSON.stringify({
      type: "ice-candidate",
      toDeviceId: "alice-phone",
      candidate: { candidate: "candidate:1 1 udp 2130706431 1.2.3.4 5000 typ srflx" }
    })
  );
  const iceAtPhone = await phone.nextMessage();
  assert.equal(iceAtPhone.type, "ice-candidate");

  // 5b. Clean 'bye' relays to target device and ends link
  aliceWeb.send(JSON.stringify({ type: "bye", toDeviceId: "alice-phone" }));
  const byeAtPhone = await phone.nextMessage();
  assert.equal(byeAtPhone.type, "bye");

  // Re-establish session link, then drop managed phone to verify peer-offline notification
  aliceWeb.send(JSON.stringify({ type: "session-request", toDeviceId: "alice-phone" }));
  await phone.nextMessage();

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
