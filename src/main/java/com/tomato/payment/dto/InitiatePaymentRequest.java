package com.tomato.payment.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

@Schema(description = "Request to initiate a pending mock payment for an existing PLACED order (amount is taken from the server order total)")
public record InitiatePaymentRequest(
        @Schema(example = "550e8400-e29b-41d4-a716-446655440000")
        @JsonProperty("order_id")
        @JsonAlias("orderId")
        @NotNull(message = "Order ID is required")
        UUID orderId
) {
}
