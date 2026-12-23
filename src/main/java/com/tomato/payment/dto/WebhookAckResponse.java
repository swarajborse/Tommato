package com.tomato.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record WebhookAckResponse(
        boolean acknowledged,
        boolean duplicate,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("event_type") String eventType,
        String status,
        String message
) {
}
