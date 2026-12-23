package com.tomato.payment.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;

public record PaymentWebhookEventRequest(
        @NotBlank(message = "Webhook event id is required")
        @Size(max = 128, message = "Webhook event id must not exceed 128 characters")
        String id,

        @NotBlank(message = "Webhook event type is required")
        @Size(max = 100, message = "Webhook event type must not exceed 100 characters")
        String type,

        @NotNull(message = "Webhook event data is required")
        @Valid
        PaymentWebhookData data
) {
    public record PaymentWebhookData(
            @JsonProperty("order_id")
            @JsonAlias("orderId")
            @NotNull(message = "Order ID is required in webhook data")
            UUID orderId,

            @NotNull(message = "Amount is required in webhook data")
            @DecimalMin(value = "0.01", message = "Payment amount must be positive")
            @Digits(integer = 10, fraction = 2, message = "Payment amount must have at most 2 decimal places")
            BigDecimal amount,

            @Pattern(regexp = "^[A-Za-z]{3}$", message = "Currency must be a 3-letter ISO code")
            String currency,

            @JsonProperty("provider_payment_id")
            @JsonAlias("providerPaymentId")
            @Size(max = 128, message = "Provider payment id must not exceed 128 characters")
            String providerPaymentId
    ) {
    }
}
