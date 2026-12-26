package com.tomato.support.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.common.exception.TooManyRequestsException;
import com.tomato.support.config.SupportAiProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SupportRateLimiterTest {

    @Test
    void shouldRejectRequestsExceedingPerUserRateLimit() {
        SupportAiProperties props = new SupportAiProperties(
                false, "", "https://api.openai.com/v1", "", "", 10000L, 250, 500, 2,
                new SupportAiProperties.DelayThresholds(20, 5, 10, 60)
        );
        SupportRateLimiter limiter = new SupportRateLimiter(props, Clock.fixed(Instant.parse("2026-12-25T12:00:00Z"), ZoneOffset.UTC));
        UUID userId = UUID.randomUUID();

        assertThatCode(() -> limiter.checkAllowed(userId)).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkAllowed(userId)).doesNotThrowAnyException();
        assertThatThrownBy(() -> limiter.checkAllowed(userId)).isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void shouldAllowRequestsAgainAfterWindowExpiresWithoutClearingActiveUsers() {
        SupportAiProperties props = new SupportAiProperties(
                false, "", "https://api.openai.com/v1", "", "", 10000L, 250, 500, 1,
                new SupportAiProperties.DelayThresholds(20, 5, 10, 60)
        );
        java.util.concurrent.atomic.AtomicReference<Instant> now =
                new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-12-26T10:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        SupportRateLimiter limiter = new SupportRateLimiter(props, mutableClock);
        UUID userA = UUID.randomUUID();
        assertThatCode(() -> limiter.checkAllowed(userA)).doesNotThrowAnyException();
        assertThatThrownBy(() -> limiter.checkAllowed(userA)).isInstanceOf(TooManyRequestsException.class);

        now.set(now.get().plusSeconds(61));
        assertThatCode(() -> limiter.checkAllowed(userA)).doesNotThrowAnyException();
    }
}
