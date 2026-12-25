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
}
