package com.tomato.rider.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.rider.location")
public record RiderLocationProperties(
        long offlineThresholdSeconds,
        long maxAgeSeconds,
        double searchRadiusKm,
        long offlineCheckIntervalMs,
        String geoKey,
        String lastSeenKey,
        String availabilityKey
) {
}
