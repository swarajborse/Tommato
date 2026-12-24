package com.tomato.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AdminDispatchOrderResponse(
        @JsonProperty("workflow_id") UUID workflowId,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("order_status") OrderStatus orderStatus,
        @JsonProperty("workflow_status") DispatchWorkflowStatus workflowStatus,
        @JsonProperty("assigned_rider_id") UUID assignedRiderId,
        @JsonProperty("current_attempt") int currentAttempt,
        @JsonProperty("max_attempts") int maxAttempts,
        @JsonProperty("next_retry_at") Instant nextRetryAt,
        @JsonProperty("last_failure_reason") String lastFailureReason,
        List<OfferSummary> offers,
        List<HistoryEntry> history
) {
    public record OfferSummary(
            @JsonProperty("offer_id") UUID offerId,
            @JsonProperty("rider_id") UUID riderId,
            DispatchOfferStatus status,
            @JsonProperty("attempt_number") int attemptNumber,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("responded_at") Instant respondedAt
    ) {
    }

    public record HistoryEntry(
            UUID id,
            @JsonProperty("offer_id") UUID offerId,
            @JsonProperty("rider_id") UUID riderId,
            @JsonProperty("event_type") DispatchHistoryEventType eventType,
            String details,
            @JsonProperty("created_at") Instant createdAt
    ) {
    }
}
