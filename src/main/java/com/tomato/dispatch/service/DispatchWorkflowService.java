package com.tomato.dispatch.service;

import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.dto.OrderReadyOutboxSignal;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchOutboxEventType;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.metrics.DispatchMetrics;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchWorkflowService {

    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchOutboxEventRepository outboxRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchHistoryRepository historyRepository;
    private final DispatchProperties properties;
    private final DispatchMetrics metrics;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public DispatchWorkflowService(
            DispatchWorkflowRepository workflowRepository,
            DispatchOutboxEventRepository outboxRepository,
            DispatchOfferRepository offerRepository,
            DispatchHistoryRepository historyRepository,
            DispatchProperties properties,
            DispatchMetrics metrics,
            ApplicationEventPublisher eventPublisher,
            Clock clock
    ) {
        this.workflowRepository = workflowRepository;
        this.outboxRepository = outboxRepository;
        this.offerRepository = offerRepository;
        this.historyRepository = historyRepository;
        this.properties = properties;
        this.metrics = metrics;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    /**
     * Must be invoked inside the same ACID transaction that transitions the order to READY.
     * Enforces single-workflow and duplicate-READY idempotency cleanly.
     */
    @Transactional
    public void enqueueOrderReadyDispatch(Order order) {
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRider() != null) {
            return;
        }

        Instant now = Instant.now(clock);
        Optional<DispatchWorkflow> existingWorkflowOpt = workflowRepository.findByOrderIdForUpdate(order.getId());
        DispatchWorkflow workflow;
        if (existingWorkflowOpt.isPresent()) {
            workflow = existingWorkflowOpt.get();
            if (workflow.getStatus() == DispatchWorkflowStatus.ASSIGNED
                    || workflow.getStatus() == DispatchWorkflowStatus.CANCELLED) {
                return;
            }
        } else {
            workflow = workflowRepository.saveAndFlush(new DispatchWorkflow(
                    order,
                    DispatchWorkflowStatus.PENDING,
                    properties.maxAttempts(),
                    now
            ));
            historyRepository.save(new DispatchHistory(
                    workflow,
                    order,
                    null,
                    null,
                    DispatchHistoryEventType.WORKFLOW_CREATED,
                    "Order became READY; dispatch workflow created"
            ));
        }

        String dedupeKey = "ORDER_READY:" + order.getId();
        Optional<DispatchOutboxEvent> existingOutbox = outboxRepository.findByDedupeKey(dedupeKey);
        if (existingOutbox.isPresent()) {
            return;
        }

        DispatchOutboxEvent outboxEvent = outboxRepository.saveAndFlush(
                new DispatchOutboxEvent(order, DispatchOutboxEventType.ORDER_READY, dedupeKey, now)
        );
        metrics.recordEventReceived();
        eventPublisher.publishEvent(new OrderReadyOutboxSignal(outboxEvent.getId(), order.getId()));
    }

    /**
     * Cancels active dispatch workflow and any open pending offer when an order leaves READY (e.g. ADMIN cancellation).
     */
    @Transactional
    public void cancelWorkflowForCancelledOrder(Order order, String reason) {
        Optional<DispatchWorkflow> workflowOpt = workflowRepository.findByOrderIdForUpdate(order.getId());
        if (workflowOpt.isEmpty()) {
            return;
        }

        Instant now = Instant.now(clock);
        DispatchWorkflow workflow = workflowOpt.get();
        Optional<DispatchOffer> pendingOfferOpt = offerRepository.findByOrderIdAndStatusForUpdate(
                order.getId(), DispatchOfferStatus.PENDING
        );
        if (pendingOfferOpt.isPresent()) {
            DispatchOffer pendingOffer = pendingOfferOpt.get();
            pendingOffer.setStatus(DispatchOfferStatus.CANCELLED);
            pendingOffer.setRespondedAt(now);
            offerRepository.saveAndFlush(pendingOffer);
            historyRepository.save(new DispatchHistory(
                    workflow,
                    order,
                    pendingOffer.getId(),
                    pendingOffer.getRider().getId(),
                    DispatchHistoryEventType.OFFER_CANCELLED,
                    reason
            ));
        }

        if (workflow.getStatus() != DispatchWorkflowStatus.CANCELLED) {
            workflow.setStatus(DispatchWorkflowStatus.CANCELLED);
            workflow.setNextRetryAt(null);
            workflow.setLastFailureReason(reason);
            workflowRepository.saveAndFlush(workflow);
            historyRepository.save(new DispatchHistory(
                    workflow,
                    order,
                    null,
                    null,
                    DispatchHistoryEventType.WORKFLOW_CANCELLED,
                    reason
            ));
        }
    }

    @Transactional
    public Optional<UUID> enqueueExhaustedRetryIfDue(UUID orderId) {
        Instant now = Instant.now(clock);
        Optional<DispatchWorkflow> workflowOpt = workflowRepository.findByOrderIdForUpdate(orderId);
        if (workflowOpt.isEmpty()) {
            return Optional.empty();
        }

        DispatchWorkflow workflow = workflowOpt.get();
        if (workflow.getStatus() != DispatchWorkflowStatus.EXHAUSTED
                || workflow.getNextRetryAt() == null
                || workflow.getNextRetryAt().isAfter(now)
                || workflow.getCurrentAttempt() >= workflow.getMaxAttempts()) {
            return Optional.empty();
        }

        Order order = workflow.getOrder();
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRider() != null) {
            workflow.setStatus(order.getAssignedRider() != null
                    ? DispatchWorkflowStatus.ASSIGNED
                    : DispatchWorkflowStatus.CANCELLED);
            workflow.setNextRetryAt(null);
            workflowRepository.saveAndFlush(workflow);
            return Optional.empty();
        }

        workflow.setStatus(DispatchWorkflowStatus.PENDING);
        workflow.setRoundStartedAt(now);
        workflow.setNextRetryAt(null);
        workflowRepository.saveAndFlush(workflow);

        String dedupeKey = "WORKFLOW_RETRY:" + order.getId() + ":" + workflow.getCurrentAttempt() + ":" + now.toEpochMilli();
        DispatchOutboxEvent retryEvent = outboxRepository.saveAndFlush(
                new DispatchOutboxEvent(order, DispatchOutboxEventType.WORKFLOW_RETRY, dedupeKey, now)
        );
        historyRepository.save(new DispatchHistory(
                workflow,
                order,
                null,
                null,
                DispatchHistoryEventType.WORKFLOW_RETRY,
                "Retrying previously exhausted dispatch workflow"
        ));
        return Optional.of(retryEvent.getId());
    }
}
