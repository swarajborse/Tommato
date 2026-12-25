package com.tomato.support.dto;

import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import java.time.Instant;
import java.util.UUID;

public record DispatchHistoryResult(
        boolean workflowExists,
        DispatchWorkflowStatus workflowStatus,
        int totalAttempts,
        int offersCreated,
        int offersRejected,
        int offersExpired,
        int offersPending,
        int offersAccepted,
        boolean riderAssigned,
        UUID assignedRiderId,
        boolean waitingForEligibleRider,
        String lastFailureReason,
        Instant firstOfferCreatedAt,
        Instant lastUpdatedAt
) {
}
