package com.tomato.security.ratelimit;

public interface RateLimiter {

    RateLimitDecision checkAndConsume(RateLimitPolicy policy, String scopeKey);
}
