package com.tomato.security.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Atomic Redis fixed-window rate limiter using a Lua INCR+EXPIRE script so
 * multiple backend replicas share consistent quotas with automatic key expiry.
 * Fails open on transient Redis errors so core flows are never blocked.
 */
@Component
public class RedisRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> FIXED_WINDOW_SCRIPT = createScript("""
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            local ttl = redis.call('TTL', KEYS[1])
            if ttl < 0 then
                redis.call('EXPIRE', KEYS[1], ARGV[1])
                ttl = tonumber(ARGV[1])
            end
            return {current, ttl}
            """);

    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties properties;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    public RedisRateLimiter(
            StringRedisTemplate redisTemplate,
            RateLimitProperties properties,
            MeterRegistry meterRegistry,
            Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
    }

    @Override
    public RateLimitDecision checkAndConsume(RateLimitPolicy policy, String scopeKey) {
        long nowSec = Instant.now(clock).getEpochSecond();
        long windowSeconds = policy.windowSeconds();
        long windowStart = (nowSec / windowSeconds) * windowSeconds;
        String safeScope = (scopeKey == null || scopeKey.isBlank()) ? "anonymous" : scopeKey;
        String redisKey = properties.keyPrefix() + ":" + policy.bucket() + ":" + safeScope + ":" + windowStart;

        try {
            @SuppressWarnings("rawtypes")
            List raw = redisTemplate.execute(
                    FIXED_WINDOW_SCRIPT,
                    List.of(redisKey),
                    Long.toString(windowSeconds)
            );
            if (raw == null || raw.size() < 2 || !(raw.get(0) instanceof Number countNum)
                    || !(raw.get(1) instanceof Number ttlNum)) {
                meterRegistry.counter("tomato.rate_limit.errors", "bucket", policy.bucket()).increment();
                log.warn("Unexpected Redis rate-limit script response for bucket={}; failing open", policy.bucket());
                return RateLimitDecision.failOpen(policy.limit());
            }

            long count = countNum.longValue();
            long ttl = Math.max(1L, ttlNum.longValue());
            if (count > policy.limit()) {
                meterRegistry.counter("tomato.rate_limit.rejected", "bucket", policy.bucket()).increment();
                return RateLimitDecision.reject(policy.limit(), ttl);
            }
            meterRegistry.counter("tomato.rate_limit.allowed", "bucket", policy.bucket()).increment();
            return RateLimitDecision.allow(policy.limit(), policy.limit() - count);
        } catch (DataAccessException | IllegalStateException ex) {
            meterRegistry.counter("tomato.rate_limit.errors", "bucket", policy.bucket()).increment();
            log.warn("Redis rate limiter unavailable for bucket={} ({}); failing open",
                    policy.bucket(), ex.getClass().getSimpleName());
            return RateLimitDecision.failOpen(policy.limit());
        }
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> createScript(String lua) {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText(lua);
        script.setResultType(List.class);
        return script;
    }
}
