/**
 * Loads and validates signaling server configuration from environment variables.
 */
export function loadConfig(env = process.env) {
  const port = parseIntOrDefault(env.PORT, 8080);
  const stunUrls = splitCsv(
    env.STUN_URLS ||
      "stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302,stun:stun.cloudflare.com:3478"
  );
  const turnUrls = splitCsv(env.TURN_URLS || "");
  const turnSharedSecret = (env.TURN_SHARED_SECRET || "").trim();
  const staticTurnUrls = splitCsv(env.STATIC_TURN_URLS || "");
  const staticTurnUsername = (env.STATIC_TURN_USERNAME || "").trim();
  const staticTurnCredential = (env.STATIC_TURN_CREDENTIAL || "").trim();
  const turnTtlSeconds = Math.min(parseIntOrDefault(env.TURN_TTL_SECONDS, 900), 3600);

  if (turnUrls.length > 0 && !turnSharedSecret) {
    throw new Error("TURN_SHARED_SECRET is required whenever TURN_URLS is configured.");
  }

  return {
    port,
    nodeEnv: env.NODE_ENV || "development",
    firebaseProjectId: (env.FIREBASE_PROJECT_ID || "").trim(),
    firebaseWebApiKey: (env.FIREBASE_WEB_API_KEY || "").trim(),
    firebaseServiceAccountJson: (env.FIREBASE_SERVICE_ACCOUNT_JSON || "").trim(),
    stunUrls,
    turnUrls,
    turnSharedSecret,
    staticTurnUrls,
    staticTurnUsername,
    staticTurnCredential,
    turnTtlSeconds,
    pairingTtlSeconds: parseIntOrDefault(env.PAIRING_TTL_SECONDS, 600),
    pairingMaxAttempts: parseIntOrDefault(env.PAIRING_MAX_ATTEMPTS, 5),
    pairingWindowMs: parseIntOrDefault(env.PAIRING_WINDOW_MS, 300_000),
    allowedOrigins: splitCsv(env.ALLOWED_ORIGINS || ""),
    authTimeoutMs: parseIntOrDefault(env.AUTH_TIMEOUT_MS, 8000),
    heartbeatIntervalMs: parseIntOrDefault(env.HEARTBEAT_INTERVAL_MS, 25_000),
    heartbeatTimeoutMs: parseIntOrDefault(env.HEARTBEAT_TIMEOUT_MS, 70_000),
    presenceGraceMs: parseIntOrDefault(env.PRESENCE_GRACE_MS, 15_000),
    signalingMaxMsgPerMin: parseIntOrDefault(env.SIGNALING_MAX_MSG_PER_MIN, 240),
    sessionPendingTtlMs: parseIntOrDefault(env.SESSION_PENDING_TTL_MS, 60_000),
    sessionMaxDurationMs: parseIntOrDefault(env.SESSION_MAX_DURATION_MS, 4 * 60 * 60 * 1000)
  };
}

function splitCsv(value) {
  return value
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
}

function parseIntOrDefault(value, fallback) {
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}
