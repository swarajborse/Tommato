package com.tomato.payment.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.payment.webhook")
public record PaymentWebhookProperties(
        String secret,
        long toleranceSeconds
) {
}
