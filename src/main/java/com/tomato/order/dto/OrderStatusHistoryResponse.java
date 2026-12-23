package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record OrderStatusHistoryResponse(
        UUID id,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("previous_status") OrderStatus previousStatus,
        @JsonProperty("new_status") OrderStatus newStatus,
        @JsonProperty("changed_by") UUID changedBy,
        String reason,
        @JsonProperty("created_at") Instant createdAt
) {
}
