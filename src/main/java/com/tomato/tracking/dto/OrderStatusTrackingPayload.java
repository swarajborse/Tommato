package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record OrderStatusTrackingPayload(
        @JsonProperty("event_id") String eventId,
        long sequence,
        @JsonProperty("order_id") UUID orderId,
        OrderStatus status,
        String reason,
        Instant timestamp
) {
}
