import crypto from "node:crypto";

/**
 * Builds WebRTC ICE configuration with STUN and short-lived HMAC-SHA1 TURN REST credentials
 * compatible with coturn (`--use-auth-secret`).
 */
export function buildIceConfig({
  uid,
  stunUrls = [],
  turnUrls = [],
  turnSharedSecret = "",
  staticTurnUrls = [],
  staticTurnUsername = "",
  staticTurnCredential = "",
  ttlSeconds = 900,
  nowMs = Date.now()
}) {
  const iceServers = [];

  if (stunUrls.length > 0) {
    iceServers.push({ urls: stunUrls });
  }

  const expiresAtSec = Math.floor(nowMs / 1000) + ttlSeconds;

  if (turnUrls.length > 0 && turnSharedSecret) {
    const username = `${expiresAtSec}:${uid}`;
    const credential = crypto
      .createHmac("sha1", turnSharedSecret)
      .update(username)
      .digest("base64");

    iceServers.push({
      urls: turnUrls,
      username,
      credential
    });
  }

  if (staticTurnUrls.length > 0 && staticTurnUsername && staticTurnCredential) {
    iceServers.push({
      urls: staticTurnUrls,
      username: staticTurnUsername,
      credential: staticTurnCredential
    });
  }

  const turnMode =
    turnUrls.length > 0 && turnSharedSecret
      ? "ephemeral-hmac"
      : staticTurnUrls.length > 0 && staticTurnUsername && staticTurnCredential
        ? "static"
        : "stun-only";

  return {
    iceServers,
    ttlSeconds,
    expiresAt: new Date(expiresAtSec * 1000).toISOString(),
    turnConfigured: turnMode !== "stun-only",
    turnMode
  };
}
