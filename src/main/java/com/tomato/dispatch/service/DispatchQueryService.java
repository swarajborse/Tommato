package com.tomato.dispatch.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.dispatch.dto.AdminDispatchOrderResponse;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only dispatch query service used by operations diagnostics and Phase 7 AI support tools
 * so external modules never couple directly to dispatch JPA repositories.
 */
@Service
public class DispatchQueryService {

    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchHistoryRepository historyRepository;

    public DispatchQueryService(
            DispatchWorkflowRepository workflowRepository,
            DispatchOfferRepository offerRepository,
            DispatchHistoryRepository historyRepository
    ) {
        this.workflowRepository = workflowRepository;
        this.offerRepository = offerRepository;
        this.historyRepository = historyRepository;
    }

    @Transactional(readOnly = true)
    public AdminDispatchOrderResponse getAdminOrderDispatchState(UUID orderId) {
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

        return new AdminDispatchOrderResponse(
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
    }

    @Transactional(readOnly = true)
    public Optional<DispatchSummary> getDispatchSummary(UUID orderId) {
        Optional<DispatchWorkflow> workflowOpt = workflowRepository.findByOrderId(orderId);
        if (workflowOpt.isEmpty()) {
            return Optional.empty();
        }
        DispatchWorkflow workflow = workflowOpt.get();
        List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId);

        int rejected = 0;
        int expired = 0;
        int pending = 0;
        int accepted = 0;
        Instant firstOfferAt = null;
        Instant lastOfferRespondedAt = null;
        for (DispatchOffer offer : offers) {
            if (firstOfferAt == null || (offer.getCreatedAt() != null && offer.getCreatedAt().isBefore(firstOfferAt))) {
                firstOfferAt = offer.getCreatedAt();
            }
            if (offer.getRespondedAt() != null
                    && (lastOfferRespondedAt == null || offer.getRespondedAt().isAfter(lastOfferRespondedAt))) {
                lastOfferRespondedAt = offer.getRespondedAt();
            }
            switch (offer.getStatus()) {
                case REJECTED -> rejected++;
                case EXPIRED -> expired++;
                case PENDING -> pending++;
                case ACCEPTED -> accepted++;
                case CANCELLED -> {
                    // Ignored in active offer counters
                }
            }
        }

        return Optional.of(new DispatchSummary(
                workflow.getStatus(),
                workflow.getCurrentAttempt(),
                workflow.getMaxAttempts(),
                offers.size(),
                rejected,
                expired,
                pending,
                accepted,
                workflow.getAssignedRider() != null ? workflow.getAssignedRider().getId() : null,
                workflow.getLastFailureReason(),
                firstOfferAt,
                lastOfferRespondedAt,
                workflow.getUpdatedAt()
        ));
    }

    public record DispatchSummary(
            DispatchWorkflowStatus workflowStatus,
            int totalAttempts,
            int maxAttempts,
            int offersCreated,
            int offersRejected,
            int offersExpired,
            int offersPending,
            int offersAccepted,
            UUID assignedRiderId,
            String lastFailureReason,
            Instant firstOfferCreatedAt,
            Instant lastOfferRespondedAt,
            Instant updatedAt
    ) {
    }
}
