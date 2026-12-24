package com.tomato.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public record RiderOfferActionResponse(
        @JsonProperty("offer_id") UUID offerId,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("rider_id") UUID riderId,
        DispatchOfferStatus status,
        @JsonProperty("order_status") OrderStatus orderStatus,
        @JsonProperty("responded_at") Instant respondedAt
) {
}
