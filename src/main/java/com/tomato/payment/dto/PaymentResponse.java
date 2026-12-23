package com.tomato.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.payment.enums.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentResponse(
        UUID id,
        @JsonProperty("order_id") UUID orderId,
        String provider,
        @JsonProperty("provider_payment_id") String providerPaymentId,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt,
        @JsonProperty("paid_at") Instant paidAt
) {
}
