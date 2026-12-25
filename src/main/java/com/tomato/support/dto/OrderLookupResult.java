package com.tomato.support.dto;

import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderLookupResult(
        UUID orderId,
        OrderStatus status,
        Instant createdAt,
        Instant updatedAt,
        PaymentEligibilityStatus paymentStatus,
        UUID assignedRiderId,
        Instant assignedAt,
        Double restaurantLatitude,
        Double restaurantLongitude,
        Double deliveryLatitude,
        Double deliveryLongitude,
        BigDecimal total,
        String currency
) {
}
