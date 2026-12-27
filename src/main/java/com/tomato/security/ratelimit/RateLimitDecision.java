package com.tomato.security.ratelimit;

public record RateLimitDecision(
        boolean allowed,
        boolean degradedFailOpen,
        int limit,
        long remaining,
        long retryAfterSeconds
) {
    public static RateLimitDecision allow(int limit, long remaining) {
        return new RateLimitDecision(true, false, limit, Math.max(0L, remaining), 0L);
    }

    public static RateLimitDecision reject(int limit, long retryAfterSeconds) {
        return new RateLimitDecision(false, false, limit, 0L, Math.max(1L, retryAfterSeconds));
    }

    public static RateLimitDecision failOpen(int limit) {
        return new RateLimitDecision(true, true, limit, limit, 0L);
    }
}
