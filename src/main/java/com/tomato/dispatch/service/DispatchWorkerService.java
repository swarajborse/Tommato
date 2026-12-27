package com.tomato.dispatch.service;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchOutboxStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.metrics.DispatchMetrics;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.OrderPaymentEligibilityChecker;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationQueryService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DispatchWorkerService {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorkerService.class);
    private static final long LEASE_SECONDS = 30L;
    private static final int MAX_TECHNICAL_RETRIES = 5;
    private static final List<DispatchOfferStatus> ACTIVE_OFFER_STATUSES =
            List.of(DispatchOfferStatus.PENDING, DispatchOfferStatus.ACCEPTED);
    private static final List<OrderStatus> ACTIVE_BATCH_STATUSES =
            List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final DispatchOutboxEventRepository outboxRepository;
    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchHistoryRepository historyRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final OrderPaymentEligibilityChecker paymentEligibilityChecker;
    private final RiderLocationQueryService riderLocationQueryService;
    private final OrderBatchCompatibilityEvaluator batchCompatibilityEvaluator;
    private final SurgeAssignmentStrategy surgeAssignmentStrategy;
    private final DispatchProperties properties;
    private final DispatchMetrics metrics;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public DispatchWorkerService(
            DispatchOutboxEventRepository outboxRepository,
            DispatchWorkflowRepository workflowRepository,
            DispatchOfferRepository offerRepository,
            DispatchHistoryRepository historyRepository,
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            OrderPaymentEligibilityChecker paymentEligibilityChecker,
            RiderLocationQueryService riderLocationQueryService,
            OrderBatchCompatibilityEvaluator batchCompatibilityEvaluator,
            SurgeAssignmentStrategy surgeAssignmentStrategy,
            DispatchProperties properties,
            DispatchMetrics metrics,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.outboxRepository = outboxRepository;
        this.workflowRepository = workflowRepository;
        this.offerRepository = offerRepository;
        this.historyRepository = historyRepository;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.paymentEligibilityChecker = paymentEligibilityChecker;
        this.riderLocationQueryService = riderLocationQueryService;
        this.batchCompatibilityEvaluator = batchCompatibilityEvaluator;
        this.surgeAssignmentStrategy = surgeAssignmentStrategy;
        this.properties = properties;
        this.metrics = metrics;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public boolean processOutboxEvent(UUID outboxEventId) {
        Instant startedAt = Instant.now(clock);
        UUID orderId = claimOutboxLease(outboxEventId);
        if (orderId == null) {
            return false;
        }

        try {
            boolean dispatched = executeDispatchForOrder(orderId, outboxEventId);
            metrics.recordDispatchLatency(Duration.between(startedAt, Instant.now(clock)));
            return dispatched;
        } catch (ServiceUnavailableException ex) {
            metrics.recordProcessingFailure();
            log.warn("Transient Redis failure while dispatching orderId={} outboxId={}: {}", orderId, outboxEventId, ex.getMessage());
            scheduleRetryAfterTransientError(outboxEventId, ex.getMessage());
            return false;
        } catch (DataIntegrityViolationException ex) {
            // Another concurrent worker created an offer / assigned the order first; verify state safely.
            metrics.recordAssignmentConflict();
            log.info("Concurrent dispatch conflict resolved at DB constraint for orderId={} outboxId={}", orderId, outboxEventId);
            markOutboxProcessed(outboxEventId);
            return false;
        } catch (RuntimeException ex) {
            metrics.recordProcessingFailure();
            log.error("Unexpected dispatch failure for orderId={} outboxId={}", orderId, outboxEventId, ex);
            scheduleRetryAfterTransientError(outboxEventId, ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Direct order dispatch entrypoint useful for deterministic concurrency testing across workers
     * without duplicating outbox claim steps. Never holds DB locks across Redis calls.
     */
    public boolean executeDispatchForOrder(UUID orderId, UUID optionalOutboxId) {
        // Step 1: Read-only precheck + excluded riders, then close TX before calling Redis GEO.
        DispatchPrecheck precheck = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            return loadPrecheck(orderId);
        });
        if (precheck == null || !precheck.eligible()) {
            if (optionalOutboxId != null) {
                if (precheck != null && precheck.exhaustWithReason() != null) {
                    markExhaustedAndCompleteOutbox(orderId, optionalOutboxId, precheck.exhaustWithReason());
                } else {
                    markOutboxProcessed(optionalOutboxId);
                }
            } else if (precheck != null && precheck.exhaustWithReason() != null) {
                markExhaustedAndCompleteOutbox(orderId, null, precheck.exhaustWithReason());
            }
            return false;
        }

        // External Redis GEO call runs completely outside database transactions & row locks.
        int fetchLimit = Math.max(properties.maxAttempts() * 3, 30);
        List<NearbyRiderCandidate> nearby = riderLocationQueryService.findNearbyAvailableRiders(
                precheck.restaurantLat(),
                precheck.restaurantLng(),
                properties.searchRadiusKm(),
                fetchLimit
        );
        List<NearbyRiderCandidate> rankedNearby = surgeAssignmentStrategy.selectAndRankCandidates(
                precheck.restaurantLat(),
                precheck.restaurantLng(),
                properties.searchRadiusKm(),
                nearby,
                fetchLimit
        );

        Set<UUID> excluded = new HashSet<>(precheck.excludedRiderIds());
        List<UUID> orderedCandidates = rankedNearby.stream()
                .map(NearbyRiderCandidate::riderId)
                .filter(id -> !excluded.contains(id))
                .toList();

        // Step 2: Short atomic TX enforcing global lock order: orders -> dispatch_workflows -> riders.
        Boolean offerCreated = transactionTemplate.execute(status ->
                commitOfferOrExhaust(orderId, optionalOutboxId, orderedCandidates, excluded)
        );
        return Boolean.TRUE.equals(offerCreated);
    }

    private UUID claimOutboxLease(UUID outboxEventId) {
        return transactionTemplate.execute(status -> {
            Instant now = Instant.now(clock);
            Optional<DispatchOutboxEvent> eventOpt = outboxRepository.claimByIdForUpdateSkipLocked(outboxEventId, now);
            if (eventOpt.isEmpty()) {
                return null;
            }
            DispatchOutboxEvent event = eventOpt.get();
            event.setStatus(DispatchOutboxStatus.PROCESSING);
            event.setLockedUntil(now.plusSeconds(LEASE_SECONDS));
            outboxRepository.saveAndFlush(event);
            return event.getOrder().getId();
        });
    }

    private DispatchPrecheck loadPrecheck(UUID orderId) {
        Optional<Order> orderOpt = orderRepository.findWithItemsById(orderId);
        if (orderOpt.isEmpty()) {
            return DispatchPrecheck.skip();
        }
        Order order = orderOpt.get();
        Optional<DispatchWorkflow> workflowOpt = workflowRepository.findByOrderId(orderId);
        if (workflowOpt.isEmpty()) {
            return DispatchPrecheck.skip();
        }
        DispatchWorkflow workflow = workflowOpt.get();

        if (order.getStatus() != OrderStatus.READY || order.getAssignedRider() != null) {
            return DispatchPrecheck.skip();
        }
        if (workflow.getStatus() == DispatchWorkflowStatus.ASSIGNED
                || workflow.getStatus() == DispatchWorkflowStatus.CANCELLED) {
            return DispatchPrecheck.skip();
        }
        if (workflow.getCurrentAttempt() >= workflow.getMaxAttempts()) {
            return DispatchPrecheck.exhaust("Maximum dispatch attempts reached (" + workflow.getMaxAttempts() + ")");
        }
        if (offerRepository.existsByOrderIdAndStatusIn(orderId, ACTIVE_OFFER_STATUSES)) {
            return DispatchPrecheck.skip();
        }

        PaymentEligibilityStatus paymentStatus = paymentEligibilityChecker.checkAcceptanceEligibility(orderId);
        if (!paymentStatus.isEligibleForAcceptance()) {
            return DispatchPrecheck.skip();
        }

        Restaurant restaurant = order.getRestaurant();
        if (restaurant.getLatitude() == null || restaurant.getLongitude() == null) {
            return DispatchPrecheck.exhaust("Restaurant coordinates are missing; cannot run GEO discovery");
        }
        if (!Double.isFinite(restaurant.getLatitude()) || !Double.isFinite(restaurant.getLongitude())
                || restaurant.getLatitude() < -90.0 || restaurant.getLatitude() > 90.0
                || restaurant.getLongitude() < -180.0 || restaurant.getLongitude() > 180.0) {
            return DispatchPrecheck.exhaust("Restaurant coordinates are invalid");
        }

        List<UUID> excluded = offerRepository.findExcludedRiderIdsForOrderRound(orderId, workflow.getRoundStartedAt());
        return DispatchPrecheck.ready(restaurant.getLatitude(), restaurant.getLongitude(), excluded);
    }

    private boolean commitOfferOrExhaust(
            UUID orderId,
            UUID optionalOutboxId,
            List<UUID> orderedCandidates,
            Set<UUID> excluded
    ) {
        Instant now = Instant.now(clock);
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        DispatchWorkflow workflow = workflowRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (order == null || workflow == null) {
            completeOutboxInCurrentTx(optionalOutboxId, now);
            return false;
        }

        if (order.getStatus() != OrderStatus.READY
                || order.getAssignedRider() != null
                || workflow.getStatus() == DispatchWorkflowStatus.ASSIGNED
                || workflow.getStatus() == DispatchWorkflowStatus.CANCELLED) {
            recordSkipIfRelevant(workflow, order, "Order is no longer READY/unassigned");
            completeOutboxInCurrentTx(optionalOutboxId, now);
            return false;
        }

        if (offerRepository.existsByOrderIdAndStatusIn(orderId, ACTIVE_OFFER_STATUSES)) {
            completeOutboxInCurrentTx(optionalOutboxId, now);
            return false;
        }

        if (!paymentEligibilityChecker.checkAcceptanceEligibility(orderId).isEligibleForAcceptance()) {
            recordSkipIfRelevant(workflow, order, "Payment is not in PAID state");
            completeOutboxInCurrentTx(optionalOutboxId, now);
            return false;
        }

        if (workflow.getCurrentAttempt() >= workflow.getMaxAttempts()) {
            exhaustWorkflow(workflow, order, now, "Maximum dispatch attempts reached", false);
            completeOutboxInCurrentTx(optionalOutboxId, now);
            return false;
        }

        Set<UUID> liveExcluded = new HashSet<>(excluded);
        liveExcluded.addAll(offerRepository.findExcludedRiderIdsForOrderRound(orderId, workflow.getRoundStartedAt()));

        Rider selectedRider = null;
        for (UUID candidateId : orderedCandidates) {
            if (liveExcluded.contains(candidateId)) {
                continue;
            }
            Optional<Rider> candidateOpt = riderRepository.findWithUserByIdForUpdate(candidateId);
            if (candidateOpt.isEmpty()) {
                continue;
            }
            Rider candidate = candidateOpt.get();
            if (!isDurableEligible(candidate)) {
                continue;
            }
            // Recheck batch cap (max 2) and pickup/delivery compatibility under the held riders row lock
            // without acquiring any cross-order row locks (preserves global lock order).
            List<Order> assignedOrders =
                    orderRepository.findByAssignedRiderIdAndStatusIn(candidate.getId(), ACTIVE_BATCH_STATUSES);
            List<DispatchOffer> pendingOffers =
                    offerRepository.findActionableOffersForRider(candidate.getId(), DispatchOfferStatus.PENDING, now);
            OrderBatchCompatibilityEvaluator.BatchCompatibilityResult batchCheck =
                    batchCompatibilityEvaluator.evaluate(order, candidate, assignedOrders, pendingOffers);
            if (!batchCheck.compatible()) {
                metrics.recordBatchRejected(batchCheck.reason());
                log.debug("Skipped riderId={} for orderId={} due to batch incompatibility: {}",
                        candidate.getId(), orderId, batchCheck.reason());
                continue;
            }
            selectedRider = candidate;
            break;
        }

        metrics.recordDispatchAttempt();
        if (selectedRider == null) {
            boolean allowRetry = workflow.getCurrentAttempt() < workflow.getMaxAttempts();
            exhaustWorkflow(workflow, order, now, "No eligible nearby riders available", allowRetry);
            completeOutboxInCurrentTx(optionalOutboxId, now);
            return false;
        }

        int attemptNumber = workflow.getCurrentAttempt() + 1;
        Instant expiresAt = now.plusSeconds(properties.offerTimeoutSeconds());
        DispatchOffer offer = offerRepository.saveAndFlush(new DispatchOffer(
                workflow,
                order,
                selectedRider,
                DispatchOfferStatus.PENDING,
                attemptNumber,
                now,
                expiresAt
        ));

        workflow.setStatus(DispatchWorkflowStatus.OFFERING);
        workflow.setCurrentAttempt(attemptNumber);
        workflow.setNextRetryAt(null);
        workflow.setLastFailureReason(null);
        workflowRepository.saveAndFlush(workflow);

        historyRepository.save(new DispatchHistory(
                workflow,
                order,
                offer.getId(),
                selectedRider.getId(),
                DispatchHistoryEventType.OFFER_CREATED,
                "Created attempt #" + attemptNumber + " expiring at " + expiresAt
        ));
        completeOutboxInCurrentTx(optionalOutboxId, now);

        metrics.recordOfferCreated();
        log.info("Created dispatch offerId={} for orderId={} riderId={} attempt={}",
                offer.getId(), orderId, selectedRider.getId(), attemptNumber);
        return true;
    }

    private boolean isDurableEligible(Rider rider) {
        return rider.isActive()
                && rider.getUser().isActive()
                && rider.isOperationallyAvailable()
                && rider.getAvailabilityStatus() == RiderAvailabilityStatus.AVAILABLE
                && rider.hasRemainingCapacity();
    }

    private void exhaustWorkflow(
            DispatchWorkflow workflow,
            Order order,
            Instant now,
            String reason,
            boolean scheduleCooldownRetry
    ) {
        workflow.setStatus(DispatchWorkflowStatus.EXHAUSTED);
        workflow.setLastFailureReason(truncate(reason, 500));
        workflow.setNextRetryAt(scheduleCooldownRetry
                ? now.plusSeconds(properties.exhaustedRetryDelaySeconds())
                : null);
        workflowRepository.saveAndFlush(workflow);

        historyRepository.save(new DispatchHistory(
                workflow,
                order,
                null,
                null,
                DispatchHistoryEventType.WORKFLOW_EXHAUSTED,
                reason
        ));
        metrics.recordWorkflowExhausted();
        log.info("Dispatch workflow exhausted for orderId={}: {}", order.getId(), reason);
    }

    private void markExhaustedAndCompleteOutbox(UUID orderId, UUID optionalOutboxId, String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = Instant.now(clock);
            Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
            DispatchWorkflow workflow = workflowRepository.findByOrderIdForUpdate(orderId).orElse(null);
            if (order != null && workflow != null
                    && workflow.getStatus() != DispatchWorkflowStatus.ASSIGNED
                    && workflow.getStatus() != DispatchWorkflowStatus.CANCELLED) {
                exhaustWorkflow(workflow, order, now, reason, false);
            }
            completeOutboxInCurrentTx(optionalOutboxId, now);
        });
    }

    private void recordSkipIfRelevant(DispatchWorkflow workflow, Order order, String reason) {
        historyRepository.save(new DispatchHistory(
                workflow,
                order,
                null,
                null,
                DispatchHistoryEventType.DISPATCH_SKIPPED,
                reason
        ));
    }

    private void markOutboxProcessed(UUID outboxEventId) {
        transactionTemplate.executeWithoutResult(status -> completeOutboxInCurrentTx(outboxEventId, Instant.now(clock)));
    }

    private void completeOutboxInCurrentTx(UUID outboxEventId, Instant now) {
        if (outboxEventId == null) {
            return;
        }
        outboxRepository.findById(outboxEventId).ifPresent(event -> {
            event.setStatus(DispatchOutboxStatus.PROCESSED);
            event.setProcessedAt(now);
            event.setLockedUntil(null);
            outboxRepository.saveAndFlush(event);
        });
    }

    private void scheduleRetryAfterTransientError(UUID outboxEventId, String error) {
        transactionTemplate.executeWithoutResult(status -> outboxRepository.findById(outboxEventId).ifPresent(event -> {
            Instant now = Instant.now(clock);
            int nextRetry = event.getRetryCount() + 1;
            event.setRetryCount(nextRetry);
            event.setLastError(truncate(error, 500));
            event.setLockedUntil(null);
            if (nextRetry >= MAX_TECHNICAL_RETRIES) {
                event.setStatus(DispatchOutboxStatus.DEAD_LETTER);
            } else {
                event.setStatus(DispatchOutboxStatus.PENDING);
                long backoffSeconds = Math.min(30L, 1L << Math.min(nextRetry, 4));
                event.setNextAttemptAt(now.plusSeconds(backoffSeconds));
            }
            outboxRepository.saveAndFlush(event);
        }));
    }

    private String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }

    private record DispatchPrecheck(
            boolean eligible,
            Double restaurantLat,
            Double restaurantLng,
            List<UUID> excludedRiderIds,
            String exhaustWithReason
    ) {
        static DispatchPrecheck skip() {
            return new DispatchPrecheck(false, null, null, List.of(), null);
        }

        static DispatchPrecheck exhaust(String reason) {
            return new DispatchPrecheck(false, null, null, List.of(), reason);
        }

        static DispatchPrecheck ready(double lat, double lng, List<UUID> excluded) {
            return new DispatchPrecheck(true, lat, lng, excluded, null);
        }
    }
}
