package com.tomato.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.support.enums.DelayClassification;
import com.tomato.support.enums.DelayConfidence;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DelayAnalysisResponse(
        @JsonProperty("order_id") UUID orderId,
        DelayClassification classification,
        DelayConfidence confidence,
        List<String> evidence,
        List<String> limitations,
        @JsonProperty("analyzed_at") Instant analyzedAt
) {
}
