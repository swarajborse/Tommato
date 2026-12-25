package com.tomato.common.event;

import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record RiderAssignedEvent(
        UUID orderId,
        UUID riderId,
        OrderStatus orderStatus,
        Double restaurantLatitude,
        Double restaurantLongitude,
        Double deliveryLatitude,
        Double deliveryLongitude,
        Instant assignedAt
) {
}
