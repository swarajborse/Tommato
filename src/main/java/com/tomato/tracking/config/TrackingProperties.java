package com.tomato.tracking.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.tracking")
public record TrackingProperties(
        SseProperties sse,
        EtaProperties eta,
        boolean heartbeatEnabled
) {
    public TrackingProperties {
        if (sse == null) {
            sse = new SseProperties(1800000L, 15000L, 20, 5000);
        }
        if (eta == null) {
            eta = new EtaProperties(25.0, 3, 5.0);
        }
    }

    public static TrackingProperties defaults() {
        return new TrackingProperties(
                new SseProperties(1800000L, 15000L, 20, 5000),
                new EtaProperties(25.0, 3, 5.0),
                true
        );
    }

    public record SseProperties(
            long timeoutMs,
            long heartbeatIntervalMs,
            int maxConnectionsPerOrder,
            int maxTotalConnections
    ) {
    }

    public record EtaProperties(
            double averageSpeedKmh,
            int pickupBufferMinutes,
            double minimumSpeedKmh
    ) {
    }
}
