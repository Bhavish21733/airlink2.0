import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { WebSocketServer } from "ws";
import { buildIceConfig } from "./turnCredentials.js";
import { SlidingWindowLimiter } from "./rateLimiter.js";
import { PairingError } from "./pairingService.js";

const RELAYABLE_TYPES = new Set([
  "session-request",
  "session-accept",
  "session-reject",
  "offer",
  "answer",
  "ice-candidate",
  "ice-restart",
  "bye"
]);

const VALID_CLIENT_TYPES = new Set(["web", "android"]);
const VALID_ROLES = new Set(["controller", "managed"]);

/**
 * Creates an HTTP + WebSocket signaling server with injected auth, pairing, and optional push wake dependencies.
 */
const REMOTE_STATIC_FILES = new Map([
  ["/remote", { file: "index.html", type: "text/html; charset=utf-8" }],
  ["/remote/", { file: "index.html", type: "text/html; charset=utf-8" }],
  ["/remote/style.css", { file: "style.css", type: "text/css; charset=utf-8" }],
  ["/remote/remote.js", { file: "remote.js", type: "application/javascript; charset=utf-8" }]
]);

export function createSignalingServer({
  config,
  verifyIdToken,
  pairingStore,
  sendPushWake = null,
  remoteWebDir = null,
  nowFn = () => Date.now()
}) {
  const pairingUidLimiter = new SlidingWindowLimiter({
    maxAttempts: config.pairingMaxAttempts,
    windowMs: config.pairingWindowMs,
    nowFn
  });
  const pairingIpLimiter = new SlidingWindowLimiter({
    maxAttempts: config.pairingMaxAttempts * 2,
    windowMs: config.pairingWindowMs,
    nowFn
  });
  const msgRateLimiter = new SlidingWindowLimiter({
    maxAttempts: config.signalingMaxMsgPerMin,
    windowMs: 60_000,
    nowFn
  });

  // Active authenticated sockets keyed by deviceId
  const sessions = new Map();
  // Active peer links: deviceId -> Set<peerDeviceId> so disconnects trigger peer-offline alerts
  const activePeers = new Map();

  const server = http.createServer(async (req, res) => {
    try {
      applyCorsHeaders(req, res, config.allowedOrigins);
      if (req.method === "OPTIONS") {
        res.writeHead(204);
        res.end();
        return;
      }

      const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
      if (req.method === "GET" && url.pathname === "/healthz") {
        sendJson(res, 200, { ok: true, service: "airlink-signaling" });
        return;
      }

      if (req.method === "GET" && url.pathname === "/api/public-config") {
        sendJson(res, 200, {
          firebaseProjectId: config.firebaseProjectId || "",
          firebaseWebApiKey: config.firebaseWebApiKey || ""
        });
        return;
      }

      if (req.method === "GET" && remoteWebDir && REMOTE_STATIC_FILES.has(url.pathname)) {
        const asset = REMOTE_STATIC_FILES.get(url.pathname);
        const fullPath = path.join(remoteWebDir, asset.file);
        if (fs.existsSync(fullPath)) {
          res.writeHead(200, { "Content-Type": asset.type });
          fs.createReadStream(fullPath).pipe(res);
          return;
        }
      }

      // All API endpoints below require valid Firebase Auth ID token
      const user = await authenticateHttp(req, verifyIdToken);
      if (!user) {
        sendJson(res, 401, { error: "Unauthorized" });
        return;
      }

      if (req.method === "GET" && url.pathname === "/api/ice-config") {
        const iceConfig = buildIceConfig({
          uid: user.uid,
          stunUrls: config.stunUrls,
          turnUrls: config.turnUrls,
          turnSharedSecret: config.turnSharedSecret,
          staticTurnUrls: config.staticTurnUrls,
          staticTurnUsername: config.staticTurnUsername,
          staticTurnCredential: config.staticTurnCredential,
          ttlSeconds: config.turnTtlSeconds,
          nowMs: nowFn()
        });
        sendJson(res, 200, iceConfig);
        return;
      }

      if (req.method === "POST" && url.pathname === "/api/pairing/create") {
        const body = await readJsonBody(req);
        const deviceId = sanitizeId(body.deviceId);
        if (!deviceId) {
          sendJson(res, 400, { error: "Valid deviceId is required." });
          return;
        }
        const created = await pairingStore.createCode({
          uid: user.uid,
          deviceId,
          deviceName: String(body.deviceName || "Android Device").slice(0, 64),
          role: VALID_ROLES.has(body.role) ? body.role : "managed",
          ttlSeconds: config.pairingTtlSeconds
        });
        sendJson(res, 201, created);
        return;
      }

      if (req.method === "POST" && url.pathname === "/api/pairing/claim") {
        const ip = getClientIp(req);
        const uidLimit = pairingUidLimiter.consume(`uid:${user.uid}`);
        const ipLimit = pairingIpLimiter.consume(`ip:${ip}`);
        if (!uidLimit.allowed || !ipLimit.allowed) {
          const retryAfter = Math.max(uidLimit.retryAfterSec, ipLimit.retryAfterSec);
          res.setHeader("Retry-After", String(retryAfter));
          sendJson(res, 429, {
            error: "Too many pairing attempts. Please wait before trying again.",
            retryAfterSec: retryAfter
          });
          return;
        }

        const body = await readJsonBody(req);
        const controllerDeviceId = sanitizeId(body.controllerDeviceId);
        const clientType = VALID_CLIENT_TYPES.has(body.clientType) ? body.clientType : null;
        if (!body.code || !controllerDeviceId || !clientType) {
          sendJson(res, 400, { error: "code, controllerDeviceId, and valid clientType are required." });
          return;
        }

        const grant = await pairingStore.claimCode({
          uid: user.uid,
          code: body.code,
          controllerDeviceId,
          clientType
        });
        sendJson(res, 200, { ok: true, grant });
        return;
      }

      if (req.method === "POST" && url.pathname === "/api/pairing/revoke") {
        const body = await readJsonBody(req);
        const targetDeviceId = sanitizeId(body.targetDeviceId);
        if (!targetDeviceId) {
          sendJson(res, 400, { error: "Valid targetDeviceId is required." });
          return;
        }
        const result = await pairingStore.revokeDevice({ uid: user.uid, targetDeviceId });
        const targetSession = sessions.get(targetDeviceId);
        if (targetSession) {
          sendWs(targetSession.ws, {
            type: "session-revoked",
            reason: "Access revoked by account owner."
          });
          targetSession.ws.close(4403, "Access revoked");
        }
        sendJson(res, 200, { ok: true, revokedCount: result.revokedCount });
        return;
      }

      if (req.method === "POST" && url.pathname === "/api/billing/verify") {
        const body = await readJsonBody(req);
        if (!body.purchaseToken || !body.productId) {
          sendJson(res, 400, { error: "purchaseToken and productId are required." });
          return;
        }
        sendJson(res, 501, {
          verified: false,
          error:
            "Server-side Google Play Developer API verification requires configuring PLAY_DEVELOPER_SERVICE_ACCOUNT credentials."
        });
        return;
      }

      if (req.method === "POST" && url.pathname === "/api/devices/wake") {
        const body = await readJsonBody(req);
        const targetDeviceId = sanitizeId(body.targetDeviceId);
        const fromDeviceId = sanitizeId(body.fromDeviceId);
        if (!targetDeviceId || !fromDeviceId) {
          sendJson(res, 400, { error: "targetDeviceId and fromDeviceId are required." });
          return;
        }
        if (!sendPushWake) {
          sendJson(res, 503, { sent: false, error: "Push wake service is not configured." });
          return;
        }
        const target = await pairingStore.getDevice({ uid: user.uid, deviceId: targetDeviceId });
        if (!target || !target.fcmToken) {
          sendJson(res, 404, {
            sent: false,
            error: "Managed device has no registered FCM token."
          });
          return;
        }
        const result = await sendPushWake({
          fcmToken: target.fcmToken,
          targetDeviceId,
          fromDeviceId,
          uid: user.uid
        });
        sendJson(res, 200, {
          sent: Boolean(result?.sent),
          bestEffort: true,
          note: "FCM wake is best-effort; Android Doze/background limits may delay delivery."
        });
        return;
      }

      sendJson(res, 404, { error: "Not found" });
    } catch (err) {
      if (err instanceof PairingError) {
        sendJson(res, err.statusCode, { error: err.message });
        return;
      }
      if (err.message === "INVALID_JSON" || err.message === "PAYLOAD_TOO_LARGE") {
        sendJson(res, 400, { error: err.message });
        return;
      }
      sendJson(res, 500, { error: "Internal server error" });
    }
  });

  const wss = new WebSocketServer({
    noServer: true,
    maxPayload: 64 * 1024
  });

  server.on("upgrade", async (req, socket, head) => {
    const origin = req.headers.origin;
    if (origin && config.allowedOrigins.length > 0 && !config.allowedOrigins.includes(origin)) {
      socket.write("HTTP/1.1 403 Forbidden\r\n\r\n");
      socket.destroy();
      return;
    }

    let upgradeUser = null;
    const authHeader = req.headers.authorization;
    if (authHeader?.startsWith("Bearer ")) {
      try {
        upgradeUser = await verifyIdToken(authHeader.slice(7).trim());
      } catch {
        socket.write("HTTP/1.1 401 Unauthorized\r\n\r\n");
        socket.destroy();
        return;
      }
    }

    wss.handleUpgrade(req, socket, head, (ws) => {
      wss.emit("connection", ws, req, upgradeUser);
    });
  });

  wss.on("connection", (ws, _req, upgradeUser) => {
    let session = null;
    ws.isAlive = true;

    const authTimer = setTimeout(() => {
      if (!session) {
        sendWs(ws, { type: "error", code: 4401, error: "Authentication timeout." });
        ws.close(4401, "Authentication timeout");
      }
    }, config.authTimeoutMs);

    ws.on("pong", () => {
      ws.isAlive = true;
    });

    ws.on("message", async (raw) => {
      let msg;
      try {
        msg = JSON.parse(raw.toString("utf8"));
      } catch {
        sendWs(ws, { type: "error", code: 4400, error: "Invalid JSON payload." });
        return;
      }

      if (!session) {
        if (msg.type !== "auth") {
          sendWs(ws, { type: "error", code: 4401, error: "Must authenticate first." });
          ws.close(4401, "Unauthenticated");
          return;
        }
        try {
          const verifiedUser = upgradeUser || (await verifyIdToken(msg.token));
          const deviceId = sanitizeId(msg.deviceId);
          const clientType = VALID_CLIENT_TYPES.has(msg.clientType) ? msg.clientType : null;
          const role = VALID_ROLES.has(msg.role) ? msg.role : null;
          if (!deviceId || !clientType || !role) {
            sendWs(ws, {
              type: "error",
              code: 4400,
              error: "Valid deviceId, clientType ('web'|'android'), and role ('controller'|'managed') are required."
            });
            ws.close(4400, "Invalid registration");
            return;
          }

          clearTimeout(authTimer);
          const existing = sessions.get(deviceId);
          if (existing && existing.uid !== verifiedUser.uid) {
            sendWs(ws, { type: "error", code: 4403, error: "Device ID belongs to another account." });
            ws.close(4403, "Forbidden deviceId");
            return;
          }
          if (existing && existing.ws !== ws) {
            existing.ws.close(4409, "Replaced by new connection");
          }

          session = {
            uid: verifiedUser.uid,
            deviceId,
            clientType,
            role,
            deviceName: String(msg.deviceName || deviceId).slice(0, 64),
            ws
          };
          sessions.set(deviceId, session);

          const iceConfig = buildIceConfig({
            uid: session.uid,
            stunUrls: config.stunUrls,
            turnUrls: config.turnUrls,
            turnSharedSecret: config.turnSharedSecret,
            staticTurnUrls: config.staticTurnUrls,
            staticTurnUsername: config.staticTurnUsername,
            staticTurnCredential: config.staticTurnCredential,
            ttlSeconds: config.turnTtlSeconds,
            nowMs: nowFn()
          });

          sendWs(ws, {
            type: "auth-ok",
            uid: session.uid,
            deviceId: session.deviceId,
            clientType: session.clientType,
            role: session.role,
            iceConfig
          });
        } catch {
          sendWs(ws, { type: "error", code: 4401, error: "Invalid Firebase token." });
          ws.close(4401, "Unauthorized");
        }
        return;
      }

      const rate = msgRateLimiter.consume(session.deviceId);
      if (!rate.allowed) {
        sendWs(ws, { type: "error", code: 4429, error: "Signaling rate limit exceeded." });
        return;
      }

      if (msg.type === "ping") {
        sendWs(ws, { type: "pong", ts: nowFn() });
        return;
      }

      if (msg.type === "list-online-peers") {
        const peers = [];
        for (const candidate of sessions.values()) {
          if (candidate.deviceId === session.deviceId) continue;
          const ok = await pairingStore.canRelay({
            uid: session.uid,
            fromDeviceId: session.deviceId,
            toDeviceId: candidate.deviceId,
            peerUid: candidate.uid
          });
          if (ok) {
            peers.push({
              deviceId: candidate.deviceId,
              deviceName: candidate.deviceName,
              clientType: candidate.clientType,
              role: candidate.role
            });
          }
        }
        sendWs(ws, { type: "online-peers", peers });
        return;
      }

      if (!RELAYABLE_TYPES.has(msg.type)) {
        sendWs(ws, { type: "error", code: 4400, error: `Unsupported signaling type: ${msg.type}` });
        return;
      }

      const toDeviceId = sanitizeId(msg.toDeviceId);
      if (!toDeviceId) {
        sendWs(ws, { type: "error", code: 4400, error: "Missing valid toDeviceId." });
        return;
      }

      const targetSession = sessions.get(toDeviceId);
      if (!targetSession) {
        sendWs(ws, { type: "peer-offline", deviceId: toDeviceId });
        return;
      }

      const allowed = await pairingStore.canRelay({
        uid: session.uid,
        fromDeviceId: session.deviceId,
        toDeviceId,
        peerUid: targetSession.uid
      });

      if (!allowed) {
        sendWs(ws, { type: "error", code: 4403, error: "Forbidden target device." });
        return;
      }

      trackPeerLink(activePeers, session.deviceId, toDeviceId);
      sendWs(targetSession.ws, {
        ...msg,
        fromDeviceId: session.deviceId,
        fromClientType: session.clientType,
        fromRole: session.role,
        fromUid: session.uid
      });

      if (msg.type === "bye") {
        unlinkPeers(activePeers, session.deviceId, toDeviceId);
      }
    });

    ws.on("close", () => {
      clearTimeout(authTimer);
      if (!session) return;
      const current = sessions.get(session.deviceId);
      if (current && current.ws === ws) {
        sessions.delete(session.deviceId);
        const linked = activePeers.get(session.deviceId);
        if (linked) {
          for (const peerId of linked) {
            const peer = sessions.get(peerId);
            if (peer) {
              sendWs(peer.ws, { type: "peer-offline", deviceId: session.deviceId });
            }
            activePeers.get(peerId)?.delete(session.deviceId);
          }
          activePeers.delete(session.deviceId);
        }
      }
    });
  });

  const heartbeatTimer = setInterval(() => {
    for (const client of wss.clients) {
      if (client.isAlive === false) {
        client.terminate();
        continue;
      }
      client.isAlive = false;
      client.ping();
    }
  }, config.heartbeatIntervalMs);
  heartbeatTimer.unref();

  return {
    server,
    wss,
    async listen(port = config.port) {
      await new Promise((resolve) => server.listen(port, resolve));
      const addr = server.address();
      return typeof addr === "object" && addr ? addr.port : port;
    },
    async close() {
      clearInterval(heartbeatTimer);
      for (const client of wss.clients) {
        client.close(1001, "Server shutting down");
      }
      await new Promise((resolve) => wss.close(resolve));
      await new Promise((resolve) => server.close(resolve));
    }
  };
}

function trackPeerLink(map, a, b) {
  if (!map.has(a)) map.set(a, new Set());
  if (!map.has(b)) map.set(b, new Set());
  map.get(a).add(b);
  map.get(b).add(a);
}

function unlinkPeers(map, a, b) {
  map.get(a)?.delete(b);
  map.get(b)?.delete(a);
}

function sendWs(ws, data) {
  if (ws.readyState === 1) {
    ws.send(JSON.stringify(data));
  }
}

async function authenticateHttp(req, verifyIdToken) {
  const header = req.headers.authorization;
  if (!header || !header.startsWith("Bearer ")) return null;
  const token = header.slice(7).trim();
  if (!token) return null;
  try {
    return await verifyIdToken(token);
  } catch {
    return null;
  }
}

function applyCorsHeaders(req, res, allowedOrigins) {
  const origin = req.headers.origin;
  if (origin && (allowedOrigins.length === 0 || allowedOrigins.includes(origin))) {
    res.setHeader("Access-Control-Allow-Origin", origin);
    res.setHeader("Vary", "Origin");
  }
  res.setHeader("Access-Control-Allow-Methods", "GET,POST,OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Authorization,Content-Type");
}

function sendJson(res, statusCode, payload) {
  res.writeHead(statusCode, { "Content-Type": "application/json" });
  res.end(JSON.stringify(payload));
}

function sanitizeId(raw) {
  if (typeof raw !== "string") return "";
  const cleaned = raw.trim();
  return /^[a-zA-Z0-9._-]{3,64}$/.test(cleaned) ? cleaned : "";
}

function getClientIp(req) {
  const forwarded = req.headers["x-forwarded-for"];
  if (typeof forwarded === "string" && forwarded.trim()) {
    return forwarded.split(",")[0].trim();
  }
  return req.socket?.remoteAddress || "unknown";
}

function readJsonBody(req, maxBytes = 32 * 1024) {
  return new Promise((resolve, reject) => {
    let total = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > maxBytes) {
        reject(new Error("PAYLOAD_TOO_LARGE"));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (chunks.length === 0) {
        resolve({});
        return;
      }
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      } catch {
        reject(new Error("INVALID_JSON"));
      }
    });
    req.on("error", reject);
  });
}
