package com.tomato.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.dispatch")
public record DispatchProperties(
        double searchRadiusKm,
        long offerTimeoutSeconds,
        int maxAttempts,
        long outboxPollIntervalMs,
        long expirationCheckIntervalMs,
        long exhaustedRetryDelaySeconds
) {
}
