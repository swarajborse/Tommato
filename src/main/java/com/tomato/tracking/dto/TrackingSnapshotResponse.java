package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record TrackingSnapshotResponse(
        @JsonProperty("event_id") String eventId,
        long sequence,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("order_status") OrderStatus orderStatus,
        TrackedRiderDto rider,
        TrackingEtaDto eta,
        @JsonProperty("recovery_mode") String recoveryMode,
        Instant timestamp
) {
}
