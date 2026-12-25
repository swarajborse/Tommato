package com.tomato.common.event;

import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record OrderStatusChangedEvent(
        UUID orderId,
        OrderStatus previousStatus,
        OrderStatus newStatus,
        UUID assignedRiderId,
        Double restaurantLatitude,
        Double restaurantLongitude,
        Double deliveryLatitude,
        Double deliveryLongitude,
        String reason,
        Instant occurredAt
) {
}
