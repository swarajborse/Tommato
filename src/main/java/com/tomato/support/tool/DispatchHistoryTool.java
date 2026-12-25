package com.tomato.support.tool;

import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.service.DispatchQueryService;
import com.tomato.support.dto.DispatchHistoryResult;
import com.tomato.support.metrics.SupportMetrics;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class DispatchHistoryTool {

    public static final String TOOL_NAME = "dispatch_history";

    private final DispatchQueryService dispatchQueryService;
    private final SupportMetrics metrics;

    public DispatchHistoryTool(DispatchQueryService dispatchQueryService, SupportMetrics metrics) {
        this.dispatchQueryService = dispatchQueryService;
        this.metrics = metrics;
    }

    public DispatchHistoryResult execute(UUID authorizedOrderId) {
        if (authorizedOrderId == null) {
            throw new IllegalArgumentException("Authorized order ID is required");
        }
        metrics.recordToolCall(TOOL_NAME);

        Optional<DispatchQueryService.DispatchSummary> summaryOpt =
                dispatchQueryService.getDispatchSummary(authorizedOrderId);
        if (summaryOpt.isEmpty()) {
            return new DispatchHistoryResult(
                    false, null, 0, 0, 0, 0, 0, 0, false, null, false, null, null, null
            );
        }

        DispatchQueryService.DispatchSummary s = summaryOpt.get();
        boolean waiting = s.assignedRiderId() == null
                && (s.workflowStatus() == DispatchWorkflowStatus.PENDING
                || s.workflowStatus() == DispatchWorkflowStatus.OFFERING
                || s.workflowStatus() == DispatchWorkflowStatus.EXHAUSTED);

        return new DispatchHistoryResult(
                true,
                s.workflowStatus(),
                s.totalAttempts(),
                s.offersCreated(),
                s.offersRejected(),
                s.offersExpired(),
                s.offersPending(),
                s.offersAccepted(),
                s.assignedRiderId() != null,
                s.assignedRiderId(),
                waiting,
                s.lastFailureReason(),
                s.firstOfferCreatedAt(),
                s.updatedAt()
        );
    }
}
