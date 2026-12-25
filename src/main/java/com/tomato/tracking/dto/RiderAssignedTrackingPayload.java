package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

public record RiderAssignedTrackingPayload(
        @JsonProperty("event_id") String eventId,
        long sequence,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("rider_id") UUID riderId,
        @JsonProperty("assigned_at") Instant assignedAt,
        TrackingEtaDto eta,
        Instant timestamp
) {
}
