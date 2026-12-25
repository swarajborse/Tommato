package com.tomato.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.enums.OrderStatus;
import com.tomato.support.enums.DelayClassification;
import com.tomato.support.enums.SupportIntent;
import java.util.List;
import java.util.UUID;

public record SupportAskResponse(
        @JsonProperty("order_id") UUID orderId,
        String answer,
        SupportIntent intent,
        @JsonProperty("order_status") OrderStatus orderStatus,
        @JsonProperty("eta_minutes") Integer etaMinutes,
        @JsonProperty("eta_available") boolean etaAvailable,
        @JsonProperty("delay_classification") DelayClassification delayClassification,
        @JsonProperty("response_source") String responseSource,
        List<String> sources,
        List<String> warnings
) {
}
