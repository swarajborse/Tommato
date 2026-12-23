package com.tomato.order.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.order")
public record OrderPolicyProperties(
        boolean allowCustomerCancelAfterAccept,
        boolean allowCustomerCancelWhenReady,
        boolean allowAdminCancelWhenReadyBeforeDispatch
) {
    public static OrderPolicyProperties defaults() {
        return new OrderPolicyProperties(true, false, true);
    }
}
