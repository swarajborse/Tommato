package com.tomato.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "tomato.dispatch")
public record DispatchProperties(
        double searchRadiusKm,
        long offerTimeoutSeconds,
        int maxAttempts,
        long outboxPollIntervalMs,
        long expirationCheckIntervalMs,
        long exhaustedRetryDelaySeconds,
        BatchingProperties batching,
        SurgeProperties surge
) {
    @ConstructorBinding
    public DispatchProperties {
        if (batching == null) {
            batching = BatchingProperties.defaults();
        }
        if (surge == null) {
            surge = SurgeProperties.defaults();
        }
    }

    public DispatchProperties(
            double searchRadiusKm,
            long offerTimeoutSeconds,
            int maxAttempts,
            long outboxPollIntervalMs,
            long expirationCheckIntervalMs,
            long exhaustedRetryDelaySeconds
    ) {
        this(
                searchRadiusKm,
                offerTimeoutSeconds,
                maxAttempts,
                outboxPollIntervalMs,
                expirationCheckIntervalMs,
                exhaustedRetryDelaySeconds,
                BatchingProperties.defaults(),
                SurgeProperties.defaults()
        );
    }

    public DispatchProperties(
            double searchRadiusKm,
            long offerTimeoutSeconds,
            int maxAttempts,
            long outboxPollIntervalMs,
            long expirationCheckIntervalMs,
            long exhaustedRetryDelaySeconds,
            BatchingProperties batching
    ) {
        this(
                searchRadiusKm,
                offerTimeoutSeconds,
                maxAttempts,
                outboxPollIntervalMs,
                expirationCheckIntervalMs,
                exhaustedRetryDelaySeconds,
                batching,
                SurgeProperties.defaults()
        );
    }

    public record BatchingProperties(
            boolean enabled,
            int maxOrdersPerRider,
            double maxPickupDistanceKm,
            double maxDeliveryDistanceKm
    ) {
        public static BatchingProperties defaults() {
            return new BatchingProperties(true, 2, 1.5, 3.0);
        }
    }

    public record SurgeProperties(
            boolean enabled,
            double demandSupplyThreshold,
            double maxRadiusMultiplier,
            double loadBalancePenaltyKmPerAssignedOrder
    ) {
        public static SurgeProperties defaults() {
            return new SurgeProperties(false, 1.5, 1.5, 0.75);
        }
    }
}
