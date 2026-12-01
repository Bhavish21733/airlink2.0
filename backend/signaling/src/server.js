import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { WebSocketServer } from "ws";
import { buildIceConfig } from "./turnCredentials.js";
import { SlidingWindowLimiter } from "./rateLimiter.js";
import { PairingError, areRolesCompatible } from "./pairingService.js";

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
  // Explicit authorized signaling sessions keyed by `${controllerDeviceId}=>${managedDeviceId}`
  const peerSessions = new Map();
  // Active peer links: deviceId -> Set<peerDeviceId> so disconnects trigger peer-offline alerts
  const activePeers = new Map();
  let nextPresenceEpoch = 1;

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

      if (req.method === "POST" && url.pathname === "/api/devices/register") {
        const body = await readJsonBody(req);
        const deviceId = sanitizeId(body.deviceId);
        const role = VALID_ROLES.has(body.role) ? body.role : null;
        const platform = VALID_CLIENT_TYPES.has(body.platform) ? body.platform : null;
        if (!deviceId || !role || !platform) {
          sendJson(res, 400, { error: "Valid deviceId, role, and platform are required." });
          return;
        }
        const registered = await pairingStore.registerDevice({
          uid: user.uid,
          deviceId,
          deviceName: String(body.deviceName || "Device").slice(0, 64),
          role,
          platform,
          fcmToken: typeof body.fcmToken === "string" ? body.fcmToken.slice(0, 512) : null,
          allowedControllerIds: Array.isArray(body.allowedControllerIds)
            ? body.allowedControllerIds.map(sanitizeId).filter(Boolean)
            : null,
          revokedControllerIds: Array.isArray(body.revokedControllerIds)
            ? body.revokedControllerIds.map(sanitizeId).filter(Boolean)
            : null,
          restrictAllowedControllers:
            typeof body.restrictAllowedControllers === "boolean" ? body.restrictAllowedControllers : null,
          explicitRestore: body.explicitRestore === true
        });
        const liveSocket = sessions.get(deviceId);
        if (
          liveSocket &&
          liveSocket.uid === user.uid &&
          (registered?.revoked === true || liveSocket.role !== role || liveSocket.clientType !== platform)
        ) {
          terminatePeerSessionsForDevice(peerSessions, activePeers, deviceId, sessions, "peer-offline");
          liveSocket.ws.close(4409, "Device registration updated");
        }
        sendJson(res, 200, { ok: true, device: registered });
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
        terminatePeerSessionsForDevice(peerSessions, activePeers, targetDeviceId, sessions, "session-revoked");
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
        const canWake = await pairingStore.canRelay({
          uid: user.uid,
          fromDeviceId,
          toDeviceId: targetDeviceId,
          peerUid: user.uid
        });
        if (!canWake) {
          sendJson(res, 403, {
            sent: false,
            error: "Caller device is not an authorized active controller for this managed device."
          });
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
      if (session) {
        session.lastHeartbeatAtMs = nowFn();
      }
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

          const registered = await pairingStore.getDevice({ uid: verifiedUser.uid, deviceId });
          if (!registered) {
            sendWs(ws, { type: "error", code: 4403, error: "Device is not registered under this account." });
            ws.close(4403, "Unregistered device");
            return;
          }
          if (registered.revoked === true) {
            sendWs(ws, { type: "error", code: 4403, error: "Device access has been revoked." });
            ws.close(4403, "Device revoked");
            return;
          }
          if (registered.role !== role || registered.platform !== clientType) {
            sendWs(ws, {
              type: "error",
              code: 4403,
              error: "Role or clientType conflicts with registered device."
            });
            ws.close(4403, "Conflicting device claim");
            return;
          }

          clearTimeout(authTimer);
          const existing = sessions.get(deviceId);
          if (existing && existing.uid !== verifiedUser.uid) {
            sendWs(ws, { type: "error", code: 4403, error: "Device ID belongs to another account." });
            ws.close(4403, "Forbidden deviceId");
            return;
          }
          const now = nowFn();
          const presenceEpoch = nextPresenceEpoch++;
          session = {
            uid: verifiedUser.uid,
            deviceId,
            clientType,
            role,
            deviceName: String(msg.deviceName || registered.deviceName || deviceId).slice(0, 64),
            supportsPresenceEvents: Boolean(msg.supportsPresenceEvents),
            connectedAtMs: now,
            lastHeartbeatAtMs: now,
            presenceEpoch,
            ws
          };
          sessions.set(deviceId, session);
          if (existing && existing.ws !== ws) {
            existing.ws.superseded = true;
            existing.ws.closeReason = "superseded";
            existing.ws.close(4409, "Replaced by new connection");
          }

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
            presenceEpoch: session.presenceEpoch,
            serverNowMs: now,
            iceConfig
          });

          void broadcastPresenceEvent(sessions, pairingStore, session, {
            type: "peer-online",
            deviceId: session.deviceId,
            deviceName: session.deviceName,
            clientType: session.clientType,
            role: session.role,
            lastHeartbeatAtMs: session.lastHeartbeatAtMs,
            connectedAtMs: session.connectedAtMs,
            presenceEpoch: session.presenceEpoch,
            ts: now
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

      session.lastHeartbeatAtMs = nowFn();
      ws.isAlive = true;

      if (msg.type === "ping") {
        sendWs(ws, {
          type: "pong",
          ts: session.lastHeartbeatAtMs,
          heartbeatAtMs: session.lastHeartbeatAtMs
        });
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
              role: candidate.role,
              lastHeartbeatAtMs: candidate.lastHeartbeatAtMs,
              connectedAtMs: candidate.connectedAtMs,
              presenceEpoch: candidate.presenceEpoch
            });
          }
        }
        sendWs(ws, { type: "online-peers", peers, serverNowMs: nowFn() });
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
        sendWs(ws, {
          type: "peer-offline",
          deviceId: toDeviceId,
          reason: "target_not_connected",
          sessionId: typeof msg.sessionId === "string" ? msg.sessionId : undefined,
          ts: nowFn()
        });
        return;
      }

      const allowed = await pairingStore.canRelay({
        uid: session.uid,
        fromDeviceId: session.deviceId,
        toDeviceId,
        peerUid: targetSession.uid
      });

      if (!allowed) {
        removePeerSessionBetween(peerSessions, session.deviceId, toDeviceId);
        unlinkPeers(activePeers, session.deviceId, toDeviceId);
        sendWs(ws, { type: "error", code: 4403, error: "Forbidden target device." });
        return;
      }

      if (!areRolesCompatible(session.role, targetSession.role)) {
        sendWs(ws, { type: "error", code: 4403, error: "Incompatible device roles for signaling." });
        return;
      }

      const now = nowFn();
      let outboundSessionId = typeof msg.sessionId === "string" ? msg.sessionId.trim() : "";

      if (msg.type === "session-request") {
        if (session.role !== "controller" || targetSession.role !== "managed") {
          sendWs(ws, {
            type: "error",
            code: 4403,
            error: "Only a controller device may request a session with a managed device."
          });
          return;
        }
        const key = pairKey(session.deviceId, toDeviceId);
        const peerSession = {
          sessionId: crypto.randomUUID(),
          uid: session.uid,
          controllerDeviceId: session.deviceId,
          managedDeviceId: toDeviceId,
          state: "pending",
          authorized: false,
          createdAtMs: now,
          acceptedAtMs: null,
          expiresAtMs: now + config.sessionPendingTtlMs
        };
        peerSessions.set(key, peerSession);
        outboundSessionId = peerSession.sessionId;
      } else if (msg.type === "session-accept" || msg.type === "session-reject") {
        if (session.role !== "managed" || targetSession.role !== "controller") {
          sendWs(ws, {
            type: "error",
            code: 4403,
            error: "Only a managed device may accept or reject a controller session request."
          });
          return;
        }
        const key = pairKey(toDeviceId, session.deviceId);
        const peerSession = peerSessions.get(key);
        const sessionMismatch =
          msg.sessionId && peerSession && String(msg.sessionId) !== peerSession.sessionId;
        if (!peerSession || peerSession.state !== "pending" || now >= peerSession.expiresAtMs || sessionMismatch) {
          if (peerSession && now >= peerSession.expiresAtMs) peerSessions.delete(key);
          sendWs(ws, {
            type: "error",
            code: 4403,
            error: "No matching pending session request to respond to."
          });
          return;
        }
        outboundSessionId = peerSession.sessionId;
        if (msg.type === "session-accept") {
          peerSession.state = "active";
          peerSession.authorized = true;
          peerSession.acceptedAtMs = now;
          peerSession.expiresAtMs = now + config.sessionMaxDurationMs;
          trackPeerLink(activePeers, session.deviceId, toDeviceId);
        } else {
          peerSession.state = "closed";
          peerSessions.delete(key);
          unlinkPeers(activePeers, session.deviceId, toDeviceId);
        }
      } else if (msg.type === "bye") {
        const match = findPeerSessionEntry(peerSessions, session.deviceId, toDeviceId);
        if (match) {
          outboundSessionId = outboundSessionId || match.session.sessionId;
          peerSessions.delete(match.key);
        }
        unlinkPeers(activePeers, session.deviceId, toDeviceId);
      } else {
        // offer, answer, ice-candidate, ice-restart require an active authorized session
        const match = findPeerSessionEntry(peerSessions, session.deviceId, toDeviceId);
        const peerSession = match?.session;
        const sessionMismatch =
          msg.sessionId && peerSession && String(msg.sessionId) !== peerSession.sessionId;
        if (
          !peerSession ||
          peerSession.state !== "active" ||
          peerSession.authorized !== true ||
          now >= peerSession.expiresAtMs ||
          sessionMismatch
        ) {
          if (match && now >= peerSession.expiresAtMs) {
            peerSessions.delete(match.key);
            unlinkPeers(activePeers, session.deviceId, toDeviceId);
          }
          sendWs(ws, {
            type: "error",
            code: 4403,
            error: "WebRTC SDP/ICE requires an active authorized session."
          });
          return;
        }
        outboundSessionId = peerSession.sessionId;
      }

      const payloadToRelay = {
        ...msg,
        fromDeviceId: session.deviceId,
        fromClientType: session.clientType,
        fromRole: session.role,
        fromUid: session.uid
      };
      if (outboundSessionId) {
        payloadToRelay.sessionId = outboundSessionId;
      }
      sendWs(targetSession.ws, payloadToRelay);
    });

    ws.on("close", () => {
      clearTimeout(authTimer);
      if (!session || ws.superseded) return;
      const current = sessions.get(session.deviceId);
      if (current && current.ws === ws) {
        const closedAtMs = nowFn();
        const closeReason = ws.closeReason || "socket_closed";
        const activeSessionIdsForPeer = new Map();
        for (const ps of peerSessions.values()) {
          if (ps.controllerDeviceId === session.deviceId) {
            activeSessionIdsForPeer.set(ps.managedDeviceId, ps.sessionId);
          } else if (ps.managedDeviceId === session.deviceId) {
            activeSessionIdsForPeer.set(ps.controllerDeviceId, ps.sessionId);
          }
        }
        sessions.delete(session.deviceId);
        removePeerSessionsForDevice(peerSessions, session.deviceId);
        const notifiedIds = new Set();
        const linked = activePeers.get(session.deviceId);
        if (linked) {
          for (const peerId of linked) {
            const peer = sessions.get(peerId);
            if (peer) {
              notifiedIds.add(peerId);
              sendWs(peer.ws, {
                type: "peer-offline",
                deviceId: session.deviceId,
                reason: closeReason,
                lastHeartbeatAtMs: session.lastHeartbeatAtMs,
                presenceEpoch: session.presenceEpoch,
                sessionId: activeSessionIdsForPeer.get(peerId) || undefined,
                ts: closedAtMs
              });
            }
            activePeers.get(peerId)?.delete(session.deviceId);
          }
          activePeers.delete(session.deviceId);
        }
        void broadcastPresenceEvent(
          sessions,
          pairingStore,
          session,
          {
            type: "peer-offline",
            deviceId: session.deviceId,
            reason: closeReason,
            lastHeartbeatAtMs: session.lastHeartbeatAtMs,
            presenceEpoch: session.presenceEpoch,
            ts: closedAtMs
          },
          notifiedIds
        );
      }
    });
  });

  const heartbeatTimer = setInterval(() => {
    const now = nowFn();
    for (const client of wss.clients) {
      if (client.isAlive === false) {
        client.closeReason = "heartbeat_timeout";
        client.terminate();
        continue;
      }
      client.isAlive = false;
      client.ping();
    }
    for (const active of sessions.values()) {
      if (config.heartbeatTimeoutMs > 0 && now - active.lastHeartbeatAtMs > config.heartbeatTimeoutMs) {
        active.ws.closeReason = "heartbeat_timeout";
        active.ws.terminate();
      }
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

function pairKey(controllerDeviceId, managedDeviceId) {
  return `${controllerDeviceId}=>${managedDeviceId}`;
}

function findPeerSessionEntry(peerSessions, aId, bId) {
  const k1 = pairKey(aId, bId);
  if (peerSessions.has(k1)) return { key: k1, session: peerSessions.get(k1) };
  const k2 = pairKey(bId, aId);
  if (peerSessions.has(k2)) return { key: k2, session: peerSessions.get(k2) };
  return null;
}

function removePeerSessionBetween(peerSessions, aId, bId) {
  peerSessions.delete(pairKey(aId, bId));
  peerSessions.delete(pairKey(bId, aId));
}

function removePeerSessionsForDevice(peerSessions, deviceId) {
  for (const [key, ps] of peerSessions.entries()) {
    if (ps.controllerDeviceId === deviceId || ps.managedDeviceId === deviceId) {
      peerSessions.delete(key);
    }
  }
}

function terminatePeerSessionsForDevice(peerSessions, activePeers, deviceId, sessions, noticeType) {
  for (const [key, ps] of peerSessions.entries()) {
    if (ps.controllerDeviceId === deviceId || ps.managedDeviceId === deviceId) {
      const peerId = ps.controllerDeviceId === deviceId ? ps.managedDeviceId : ps.controllerDeviceId;
      const peer = sessions.get(peerId);
      if (peer) {
        sendWs(peer.ws, {
          type: noticeType,
          deviceId,
          sessionId: ps.sessionId,
          reason: noticeType === "session-revoked" ? "Access revoked by account owner." : "Peer unavailable."
        });
      }
      unlinkPeers(activePeers, deviceId, peerId);
      peerSessions.delete(key);
    }
  }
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

async function broadcastPresenceEvent(sessions, pairingStore, sourceSession, payload, excludeDeviceIds = new Set()) {
  for (const candidate of sessions.values()) {
    if (!candidate.supportsPresenceEvents) continue;
    if (candidate.deviceId === sourceSession.deviceId) continue;
    if (excludeDeviceIds.has(candidate.deviceId)) continue;
    const candidateAsController = candidate.role === "controller" && sourceSession.role === "managed";
    const ok = await pairingStore.canRelay(
      candidateAsController || candidate.role !== "managed"
        ? {
            uid: candidate.uid,
            fromDeviceId: candidate.deviceId,
            toDeviceId: sourceSession.deviceId,
            peerUid: sourceSession.uid
          }
        : {
            uid: sourceSession.uid,
            fromDeviceId: sourceSession.deviceId,
            toDeviceId: candidate.deviceId,
            peerUid: candidate.uid
          }
    );
    if (ok) {
      sendWs(candidate.ws, payload);
    }
  }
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
