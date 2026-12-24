package com.tomato.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import java.time.Instant;
import java.util.UUID;

public record NearbyRiderCandidate(
        @JsonProperty("rider_id") UUID riderId,
        @JsonProperty("user_id") UUID userId,
        @JsonProperty("rider_name") String riderName,
        double latitude,
        double longitude,
        @JsonProperty("distance_km") double distanceKm,
        @JsonProperty("last_seen_at") Instant lastSeenAt,
        int capacity,
        @JsonProperty("assigned_order_count") int assignedOrderCount,
        @JsonProperty("remaining_capacity") int remainingCapacity,
        RiderAvailabilityStatus status
) {
}
