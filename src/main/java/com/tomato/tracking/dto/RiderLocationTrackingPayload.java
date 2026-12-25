package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

public record RiderLocationTrackingPayload(
        @JsonProperty("event_id") String eventId,
        long sequence,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("rider_id") UUID riderId,
        double lat,
        double lng,
        @JsonProperty("location_updated_at") Instant locationUpdatedAt
) {
}
