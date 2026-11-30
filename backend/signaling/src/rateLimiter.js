/**
 * In-memory sliding-window rate limiter for pairing attempts and signaling frames.
 */
export class SlidingWindowLimiter {
  constructor({ maxAttempts, windowMs, nowFn = () => Date.now() }) {
    this.maxAttempts = maxAttempts;
    this.windowMs = windowMs;
    this.nowFn = nowFn;
    this.buckets = new Map();
  }

  consume(key) {
    const now = this.nowFn();
    const cutoff = now - this.windowMs;
    const timestamps = (this.buckets.get(key) || []).filter((ts) => ts > cutoff);

    if (timestamps.length >= this.maxAttempts) {
      this.buckets.set(key, timestamps);
      const oldest = timestamps[0];
      const retryAfterSec = Math.max(1, Math.ceil((oldest + this.windowMs - now) / 1000));
      return { allowed: false, remaining: 0, retryAfterSec };
    }

    timestamps.push(now);
    this.buckets.set(key, timestamps);
    return {
      allowed: true,
      remaining: Math.max(0, this.maxAttempts - timestamps.length),
      retryAfterSec: 0
    };
  }

  reset(key) {
    this.buckets.delete(key);
  }
}
