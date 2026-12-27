package com.tomato.security.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.rate-limit")
public record RateLimitProperties(
        boolean enabled,
        String keyPrefix,
        boolean trustForwardedHeaders,
        int trustedProxyHops,
        PolicyProperties authLogin,
        PolicyProperties authRegister,
        PolicyProperties ordersCreate,
        PolicyProperties riderLocation,
        PolicyProperties paymentWebhook,
        PolicyProperties supportAsk,
        PolicyProperties evalActors
) {
    public RateLimitProperties {
        if (keyPrefix == null || keyPrefix.isBlank()) {
            keyPrefix = "tomato:rl";
        }
        if (trustedProxyHops <= 0) {
            trustedProxyHops = 1;
        }
        if (authLogin == null) {
            authLogin = new PolicyProperties(20, 60L);
        }
        if (authRegister == null) {
            authRegister = new PolicyProperties(10, 60L);
        }
        if (ordersCreate == null) {
            ordersCreate = new PolicyProperties(60, 60L);
        }
        if (riderLocation == null) {
            riderLocation = new PolicyProperties(30, 60L);
        }
        if (paymentWebhook == null) {
            paymentWebhook = new PolicyProperties(600, 60L);
        }
        if (supportAsk == null) {
            // limit <= 0 inherits tomato.ai.rate-limit-per-minute for backward compatibility.
            supportAsk = new PolicyProperties(0, 60L);
        }
        if (evalActors == null) {
            evalActors = new PolicyProperties(20, 60L);
        }
    }

    public static RateLimitProperties defaults() {
        return new RateLimitProperties(
                true,
                "tomato:rl",
                false,
                1,
                new PolicyProperties(20, 60L),
                new PolicyProperties(10, 60L),
                new PolicyProperties(60, 60L),
                new PolicyProperties(30, 60L),
                new PolicyProperties(600, 60L),
                new PolicyProperties(0, 60L),
                new PolicyProperties(20, 60L)
        );
    }

    public record PolicyProperties(int limit, long windowSeconds) {
    }
}
