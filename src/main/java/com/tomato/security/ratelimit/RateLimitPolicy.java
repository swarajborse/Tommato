package com.tomato.security.ratelimit;

public record RateLimitPolicy(String bucket, int limit, long windowSeconds) {

    public RateLimitPolicy {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("Rate limit bucket must be non-blank");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("Rate limit must be positive for bucket: " + bucket);
        }
        if (windowSeconds <= 0) {
            throw new IllegalArgumentException("Rate limit windowSeconds must be positive for bucket: " + bucket);
        }
    }
}
