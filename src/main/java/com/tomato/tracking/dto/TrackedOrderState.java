package com.tomato.tracking.dto;

import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Immutable read model materialized inside a read-only database transaction before building
 * SSE snapshots so no JPA lazy-loading or DB connections remain open during streaming I/O.
 */
public record TrackedOrderState(
        UUID orderId,
        OrderStatus orderStatus,
        UUID assignedRiderId,
        Double restaurantLatitude,
        Double restaurantLongitude,
        Double deliveryLatitude,
        Double deliveryLongitude,
        Instant assignedAt
) {
    public TrackedOrderState(
            UUID orderId,
            OrderStatus orderStatus,
            UUID assignedRiderId,
            Double restaurantLatitude,
            Double restaurantLongitude,
            Double deliveryLatitude,
            Double deliveryLongitude
    ) {
        this(
                orderId,
                orderStatus,
                assignedRiderId,
                restaurantLatitude,
                restaurantLongitude,
                deliveryLatitude,
                deliveryLongitude,
                null
        );
    }
}
