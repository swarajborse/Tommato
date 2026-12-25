package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

public record EtaUpdateTrackingPayload(
        @JsonProperty("event_id") String eventId,
        long sequence,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("eta_minutes") Integer etaMinutes,
        boolean available,
        @JsonProperty("distance_km") Double distanceKm,
        @JsonProperty("is_estimate") boolean isEstimate,
        @JsonProperty("calculated_at") Instant calculatedAt,
        String reason
) {
}
