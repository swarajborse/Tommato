package com.tomato.dispatch.controller;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.dispatch.dto.AdminDispatchOrderResponse;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/dispatch")
@Tag(name = "Admin Dispatch", description = "Administrative dispatch workflow and audit inspection endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class AdminDispatchController {

    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchHistoryRepository historyRepository;

    public AdminDispatchController(
            DispatchWorkflowRepository workflowRepository,
            DispatchOfferRepository offerRepository,
            DispatchHistoryRepository historyRepository
    ) {
        this.workflowRepository = workflowRepository;
        this.offerRepository = offerRepository;
        this.historyRepository = historyRepository;
    }

    @GetMapping("/orders/{orderId}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    @Operation(summary = "Inspect dispatch workflow, offers, and history for an order")
    public ResponseEntity<ApiResponse<AdminDispatchOrderResponse>> getOrderDispatchState(
            @PathVariable UUID orderId
    ) {
        DispatchWorkflow workflow = workflowRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch workflow not found for order"));

        var offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).stream()
                .map(o -> new AdminDispatchOrderResponse.OfferSummary(
                        o.getId(),
                        o.getRider().getId(),
                        o.getStatus(),
                        o.getAttemptNumber(),
                        o.getCreatedAt(),
                        o.getExpiresAt(),
                        o.getRespondedAt()
                ))
                .toList();

        var history = historyRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
                .map(h -> new AdminDispatchOrderResponse.HistoryEntry(
                        h.getId(),
                        h.getOfferId(),
                        h.getRiderId(),
                        h.getEventType(),
                        h.getDetails(),
                        h.getCreatedAt()
                ))
                .toList();

        AdminDispatchOrderResponse response = new AdminDispatchOrderResponse(
                workflow.getId(),
                workflow.getOrder().getId(),
                workflow.getOrder().getStatus(),
                workflow.getStatus(),
                workflow.getAssignedRider() != null ? workflow.getAssignedRider().getId() : null,
                workflow.getCurrentAttempt(),
                workflow.getMaxAttempts(),
                workflow.getNextRetryAt(),
                workflow.getLastFailureReason(),
                offers,
                history
        );
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
