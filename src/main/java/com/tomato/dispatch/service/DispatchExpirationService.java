package com.tomato.dispatch.service;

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
import com.tomato.order.repository.OrderRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DispatchExpirationService {

    private static final Logger log = LoggerFactory.getLogger(DispatchExpirationService.class);

    private final DispatchOfferRepository offerRepository;
    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchOutboxEventRepository outboxRepository;
    private final DispatchHistoryRepository historyRepository;
    private final OrderRepository orderRepository;
    private final DispatchMetrics metrics;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public DispatchExpirationService(
            DispatchOfferRepository offerRepository,
            DispatchWorkflowRepository workflowRepository,
            DispatchOutboxEventRepository outboxRepository,
            DispatchHistoryRepository historyRepository,
            OrderRepository orderRepository,
            DispatchMetrics metrics,
            ApplicationEventPublisher eventPublisher,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.offerRepository = offerRepository;
        this.workflowRepository = workflowRepository;
        this.outboxRepository = outboxRepository;
        this.historyRepository = historyRepository;
        this.orderRepository = orderRepository;
        this.metrics = metrics;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public int expireDueOffers() {
        Instant now = Instant.now(clock);
        List<UUID> dueOfferIds = offerRepository.findExpiredPendingOfferIds(now);
        int expiredCount = 0;
        for (UUID offerId : dueOfferIds) {
            try {
                if (expireSingleOffer(offerId)) {
                    expiredCount++;
                }
            } catch (RuntimeException ex) {
                metrics.recordProcessingFailure();
                log.warn("Error expiring dispatch offer offerId={}: {}", offerId, ex.getMessage());
            }
        }
        return expiredCount;
    }

    public boolean expireSingleOffer(UUID offerId) {
        Optional<DispatchOffer> previewOpt = offerRepository.findWithAssociationsById(offerId);
        if (previewOpt.isEmpty() || previewOpt.get().getStatus() != DispatchOfferStatus.PENDING) {
            return false;
        }
        UUID orderId = previewOpt.get().getOrder().getId();

        Boolean expired = transactionTemplate.execute(status -> {
            // Strict global lock order: orders -> dispatch_workflows -> dispatch_offers
            Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
            DispatchWorkflow workflow = workflowRepository.findByOrderIdForUpdate(orderId).orElse(null);
            DispatchOffer offer = offerRepository.findByIdForUpdate(offerId).orElse(null);
            if (order == null || workflow == null || offer == null) {
                return false;
            }

            Instant now = Instant.now(clock);
            if (offer.getStatus() != DispatchOfferStatus.PENDING || now.isBefore(offer.getExpiresAt())) {
                return false;
            }

            offer.setStatus(DispatchOfferStatus.EXPIRED);
            offer.setRespondedAt(now);
            offerRepository.saveAndFlush(offer);

            historyRepository.save(new DispatchHistory(
                    workflow,
                    order,
                    offer.getId(),
                    offer.getRider().getId(),
                    DispatchHistoryEventType.OFFER_EXPIRED,
                    "Offer expired after timeout at " + offer.getExpiresAt()
            ));
            metrics.recordOfferExpired();

            if (order.getStatus() == OrderStatus.READY
                    && order.getAssignedRider() == null
                    && workflow.getStatus() != DispatchWorkflowStatus.ASSIGNED
                    && workflow.getStatus() != DispatchWorkflowStatus.CANCELLED) {
                workflow.setStatus(DispatchWorkflowStatus.PENDING);
                workflowRepository.saveAndFlush(workflow);

                String dedupeKey = "OFFER_EXPIRED:" + offer.getId();
                if (outboxRepository.findByDedupeKey(dedupeKey).isEmpty()) {
                    DispatchOutboxEvent nextEvent = outboxRepository.saveAndFlush(
                            new DispatchOutboxEvent(order, DispatchOutboxEventType.OFFER_EXPIRED, dedupeKey, now)
                    );
                    metrics.recordEventReceived();
                    eventPublisher.publishEvent(new OrderReadyOutboxSignal(nextEvent.getId(), order.getId()));
                }
            }

            log.info("Offer expired: offerId={} orderId={} riderId={}",
                    offer.getId(), order.getId(), offer.getRider().getId());
            return true;
        });

        return Boolean.TRUE.equals(expired);
    }
}
