package com.tomato.payment.dto;

public record PaymentInitiationResult(
        String provider,
        String providerPaymentId
) {
}
