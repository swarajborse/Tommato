package com.tomato.security.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.TooManyRequestsException;
import com.tomato.eval.config.EvalProperties;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.support.security.SupportRateLimiter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerMapping;

class RedisRateLimiterTest {

    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-12-27T08:00:00Z"), ZoneOffset.UTC);

    @Test
    @SuppressWarnings("unchecked")
    void allowsWithinLimitAndRejectsWithRetryAfterWhenExceeded() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisRateLimiter limiter = new RedisRateLimiter(redis, RateLimitProperties.defaults(), registry, fixedClock);
        RateLimitPolicy policy = new RateLimitPolicy("auth_login", 2, 60L);

        when(redis.execute(any(DefaultRedisScript.class), anyList(), any()))
                .thenReturn(List.of(1L, 60L))
                .thenReturn(List.of(2L, 55L))
                .thenReturn(List.of(3L, 42L));

        RateLimitDecision d1 = limiter.checkAndConsume(policy, "ip:1.2.3.4");
        RateLimitDecision d2 = limiter.checkAndConsume(policy, "ip:1.2.3.4");
        RateLimitDecision d3 = limiter.checkAndConsume(policy, "ip:1.2.3.4");

        assertThat(d1.allowed()).isTrue();
        assertThat(d1.remaining()).isEqualTo(1L);
        assertThat(d2.allowed()).isTrue();
        assertThat(d2.remaining()).isEqualTo(0L);
        assertThat(d3.allowed()).isFalse();
        assertThat(d3.remaining()).isEqualTo(0L);
        assertThat(d3.retryAfterSeconds()).isEqualTo(42L);
        assertThat(registry.counter("tomato.rate_limit.allowed", "bucket", "auth_login").count()).isEqualTo(2.0);
        assertThat(registry.counter("tomato.rate_limit.rejected", "bucket", "auth_login").count()).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenRedisThrowsOrReturnsMalformedResult() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisRateLimiter limiter = new RedisRateLimiter(redis, RateLimitProperties.defaults(), registry, fixedClock);
        RateLimitPolicy policy = new RateLimitPolicy("auth_login", 2, 60L);

        when(redis.execute(any(DefaultRedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("down"))
                .thenReturn(null);

        RateLimitDecision d1 = limiter.checkAndConsume(policy, "ip:1.2.3.4");
        RateLimitDecision d2 = limiter.checkAndConsume(policy, "ip:1.2.3.4");

        assertThat(d1.allowed()).isTrue();
        assertThat(d1.degradedFailOpen()).isTrue();
        assertThat(d2.allowed()).isTrue();
        assertThat(d2.degradedFailOpen()).isTrue();
        assertThat(registry.counter("tomato.rate_limit.errors", "bucket", "auth_login").count()).isEqualTo(2.0);
    }

    @Test
    void interceptorFailsOpenOnRedisBlipAndUsesSupportFallbackForSupportAsk() {
        RateLimiter failingLimiter = (policy, scopeKey) -> RateLimitDecision.failOpen(policy.limit());
        SupportAiProperties aiProps = new SupportAiProperties(
                false, "", "https://api.openai.com/v1", "", "", 10000L, 250, 500, 1,
                new SupportAiProperties.DelayThresholds(20, 5, 10, 60)
        );
        SupportRateLimiter supportFallback = new SupportRateLimiter(aiProps, fixedClock);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(
                failingLimiter,
                RateLimitProperties.defaults(),
                new ClientIpResolver(RateLimitProperties.defaults()),
                aiProps,
                supportFallback,
                new EvalProperties(true, 500, 100, 1000)
        );

        MockHttpServletRequest loginReq = new MockHttpServletRequest("POST", "/api/auth/login");
        loginReq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/auth/login");
        assertThat(interceptor.preHandle(loginReq, new MockHttpServletResponse(), new Object())).isTrue();

        com.tomato.security.authentication.UserPrincipal principal =
                mock(com.tomato.security.authentication.UserPrincipal.class);
        when(principal.getId()).thenReturn(UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of())
        );
        try {
            MockHttpServletRequest supportReq = new MockHttpServletRequest("POST", "/api/support/ask");
            supportReq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/support/ask");
            assertThat(interceptor.preHandle(supportReq, new MockHttpServletResponse(), new Object())).isTrue();
            assertThatThrownBy(() -> interceptor.preHandle(supportReq, new MockHttpServletResponse(), new Object()))
                    .isInstanceOf(TooManyRequestsException.class)
                    .satisfies(ex -> {
                        TooManyRequestsException tmre = (TooManyRequestsException) ex;
                        assertThat(tmre.getRetryAfterSeconds()).isNotNull().isGreaterThanOrEqualTo(1L);
                        assertThat(tmre.getRateLimit()).isEqualTo(1);
                        assertThat(tmre.getRateLimitRemaining()).isEqualTo(0L);
                    });
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
