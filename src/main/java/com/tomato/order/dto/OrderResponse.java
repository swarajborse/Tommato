package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.enums.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        OrderStatus status,
        BigDecimal total,
        @JsonProperty("customer_id") UUID customerId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        String currency,
        @JsonProperty("delivery_address") String deliveryAddress,
        @JsonProperty("delivery_latitude") Double deliveryLatitude,
        @JsonProperty("delivery_longitude") Double deliveryLongitude,
        List<OrderItemResponse> items,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
