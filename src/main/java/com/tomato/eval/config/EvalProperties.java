package com.tomato.eval.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.eval")
public record EvalProperties(
        boolean enabled,
        int maxRiders,
        int maxRestaurants,
        int maxCustomers
) {
    public static EvalProperties defaults() {
        return new EvalProperties(false, 500, 100, 1000);
    }
}
