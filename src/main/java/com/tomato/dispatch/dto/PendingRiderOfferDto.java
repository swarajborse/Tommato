package com.tomato.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import java.time.Instant;
import java.util.UUID;

public record PendingRiderOfferDto(
        @JsonProperty("offer_id") UUID offerId,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("rider_id") UUID riderId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        @JsonProperty("restaurant_name") String restaurantName,
        @JsonProperty("restaurant_latitude") Double restaurantLatitude,
        @JsonProperty("restaurant_longitude") Double restaurantLongitude,
        @JsonProperty("delivery_latitude") Double deliveryLatitude,
        @JsonProperty("delivery_longitude") Double deliveryLongitude,
        DispatchOfferStatus status,
        @JsonProperty("attempt_number") int attemptNumber,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("expires_at") Instant expiresAt
) {
}
