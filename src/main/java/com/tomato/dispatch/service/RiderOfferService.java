package com.tomato.dispatch.service;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.event.RiderAssignedEvent;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.dispatch.dto.OrderReadyOutboxSignal;
import com.tomato.dispatch.dto.PendingRiderOfferDto;
import com.tomato.dispatch.dto.RiderOfferActionResponse;
import com.tomato.dispatch.dto.RiderOffersResponse;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchOutboxEventType;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.exception.DispatchConflictException;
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
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.rider.service.RiderLocationStore;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.enums.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RiderOfferService {

    private static final Logger log = LoggerFactory.getLogger(RiderOfferService.class);
    private static final List<OrderStatus> ACTIVE_BATCH_STATUSES =
            List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final DispatchOfferRepository offerRepository;
    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchOutboxEventRepository outboxRepository;
    private final DispatchHistoryRepository historyRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final OrderPaymentEligibilityChecker paymentEligibilityChecker;
    private final RiderLocationQueryService riderLocationQueryService;
    private final RiderLocationStore riderLocationStore;
    private final RiderLocationProperties riderLocationProperties;
    private final OrderBatchCompatibilityEvaluator batchCompatibilityEvaluator;
    private final DispatchMetrics metrics;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public RiderOfferService(
            DispatchOfferRepository offerRepository,
            DispatchWorkflowRepository workflowRepository,
            DispatchOutboxEventRepository outboxRepository,
            DispatchHistoryRepository historyRepository,
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            OrderPaymentEligibilityChecker paymentEligibilityChecker,
            RiderLocationQueryService riderLocationQueryService,
            RiderLocationStore riderLocationStore,
            RiderLocationProperties riderLocationProperties,
            OrderBatchCompatibilityEvaluator batchCompatibilityEvaluator,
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
        this.riderRepository = riderRepository;
        this.paymentEligibilityChecker = paymentEligibilityChecker;
        this.riderLocationQueryService = riderLocationQueryService;
        this.riderLocationStore = riderLocationStore;
        this.riderLocationProperties = riderLocationProperties;
        this.batchCompatibilityEvaluator = batchCompatibilityEvaluator;
        this.metrics = metrics;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getPendingOffers(UUID pathRiderId, UserPrincipal principal) {
        Rider callerRider = authorizeCallerRider(pathRiderId, principal);
        Instant now = Instant.now(clock);
        List<PendingRiderOfferDto> offers = offerRepository
                .findActionableOffersForRider(callerRider.getId(), DispatchOfferStatus.PENDING, now)
                .stream()
                .map(this::toPendingOfferDto)
                .toList();
        return new RiderOffersResponse(offers);
    }

    public RiderOfferActionResponse acceptOffer(UUID pathRiderId, UUID offerId, UserPrincipal principal) {
        AuthorizedOfferPreview preview = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            Rider callerRider = authorizeCallerRider(pathRiderId, principal);
            DispatchOffer offer = offerRepository.findWithAssociationsById(offerId)
                    .orElseThrow(() -> new ResourceNotFoundException("Dispatch offer not found"));
            if (!offer.getRider().getId().equals(callerRider.getId())) {
                throw new ForbiddenOperationException("Riders may only act on offers issued to them");
            }
            return new AuthorizedOfferPreview(callerRider.getId(), offer.getOrder().getId());
        });
        if (preview == null) {
            throw new IllegalStateException("Failed to authorize rider offer acceptance");
        }

        // Verify live Redis online state BEFORE acquiring PostgreSQL row locks.
        boolean online = riderLocationQueryService.isRiderOnline(preview.riderId());
        if (!online) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Rider must be online with an active location heartbeat to accept offers");
        }

        AcceptanceCommitResult result = transactionTemplate.execute(status ->
                executeAtomicAcceptance(preview.riderId(), preview.orderId(), offerId)
        );
        if (result == null) {
            throw new IllegalStateException("Failed to commit atomic offer acceptance");
        }

        if (result.becameBusy()) {
            syncRedisAvailabilitySafely(preview.riderId(), RiderAvailabilityStatus.BUSY);
        }

        metrics.recordOfferAccepted();
        log.info("Offer accepted atomically: offerId={} orderId={} riderId={} assignedCount={}",
                offerId, preview.orderId(), preview.riderId(), result.assignedCount());
        return result.response();
    }

    @Transactional
    public RiderOfferActionResponse rejectOffer(UUID pathRiderId, UUID offerId, UserPrincipal principal) {
        Rider callerRider = authorizeCallerRider(pathRiderId, principal);
        DispatchOffer preview = offerRepository.findWithAssociationsById(offerId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch offer not found"));
        if (!preview.getRider().getId().equals(callerRider.getId())) {
            throw new ForbiddenOperationException("Riders may only act on offers issued to them");
        }

        UUID orderId = preview.getOrder().getId();
        // Global lock order: orders -> dispatch_workflows -> dispatch_offers
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        DispatchWorkflow workflow = workflowRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch workflow not found"));
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch offer not found"));

        if (!offer.getRider().getId().equals(callerRider.getId())) {
            throw new ForbiddenOperationException("Riders may only act on offers issued to them");
        }

        Instant now = Instant.now(clock);
        validatePendingNotExpired(offer, now);

        if (order.getStatus() != OrderStatus.READY || order.getAssignedRider() != null) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Order is no longer available for dispatch rejection");
        }

        offer.setStatus(DispatchOfferStatus.REJECTED);
        offer.setRespondedAt(now);
        offerRepository.saveAndFlush(offer);

        if (workflow.getStatus() != DispatchWorkflowStatus.ASSIGNED
                && workflow.getStatus() != DispatchWorkflowStatus.CANCELLED) {
            workflow.setStatus(DispatchWorkflowStatus.PENDING);
            workflowRepository.saveAndFlush(workflow);
        }

        historyRepository.save(new DispatchHistory(
                workflow,
                order,
                offer.getId(),
                callerRider.getId(),
                DispatchHistoryEventType.OFFER_REJECTED,
                "Offer rejected by rider; scheduling next eligible rider"
        ));

        String dedupeKey = "OFFER_REJECTED:" + offer.getId();
        if (outboxRepository.findByDedupeKey(dedupeKey).isEmpty()) {
            DispatchOutboxEvent nextEvent = outboxRepository.saveAndFlush(
                    new DispatchOutboxEvent(order, DispatchOutboxEventType.OFFER_REJECTED, dedupeKey, now)
            );
            metrics.recordEventReceived();
            eventPublisher.publishEvent(new OrderReadyOutboxSignal(nextEvent.getId(), order.getId()));
        }

        metrics.recordOfferRejected();
        log.info("Offer rejected: offerId={} orderId={} riderId={}", offerId, orderId, callerRider.getId());
        return new RiderOfferActionResponse(
                offer.getId(),
                order.getId(),
                callerRider.getId(),
                DispatchOfferStatus.REJECTED,
                order.getStatus(),
                now
        );
    }

    private AcceptanceCommitResult executeAtomicAcceptance(UUID riderId, UUID orderId, UUID offerId) {
        // Strict global lock order: orders -> dispatch_workflows -> dispatch_offers -> riders
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        DispatchWorkflow workflow = workflowRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch workflow not found"));
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch offer not found"));
        Rider rider = riderRepository.findWithUserByIdForUpdate(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("Rider profile not found"));

        if (!offer.getRider().getId().equals(rider.getId())) {
            throw new ForbiddenOperationException("Riders may only act on offers issued to them");
        }

        Instant now = Instant.now(clock);
        validatePendingNotExpired(offer, now);

        if (order.getStatus() != OrderStatus.READY || order.getAssignedRider() != null) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Order is no longer available for rider assignment");
        }

        if (workflow.getStatus() == DispatchWorkflowStatus.ASSIGNED
                || workflow.getStatus() == DispatchWorkflowStatus.CANCELLED) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Dispatch workflow is already terminated (" + workflow.getStatus() + ")");
        }

        PaymentEligibilityStatus paymentStatus = paymentEligibilityChecker.checkAcceptanceEligibility(orderId);
        if (!paymentStatus.isEligibleForAcceptance()) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Order payment is not eligible for assignment (" + paymentStatus + ")");
        }

        if (!rider.isActive() || !rider.getUser().isActive()) {
            throw new ForbiddenOperationException("Inactive rider cannot accept dispatch offers");
        }
        if (!rider.isOperationallyAvailable()) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Rider is operationally unavailable for assignment");
        }
        if (!rider.hasRemainingCapacity()) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException("Rider has reached maximum assigned order capacity");
        }

        // Atomically recheck max-2 batch cap and pickup/delivery compatibility under the held riders row lock
        // without locking any other order row (preserves strict global lock order).
        List<Order> activeAssignedOrders =
                orderRepository.findByAssignedRiderIdAndStatusIn(rider.getId(), ACTIVE_BATCH_STATUSES);
        OrderBatchCompatibilityEvaluator.BatchCompatibilityResult batchCheck =
                batchCompatibilityEvaluator.evaluate(order, rider, activeAssignedOrders, List.of());
        if (!batchCheck.compatible()) {
            metrics.recordBatchRejected(batchCheck.reason());
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException(
                    "Offer cannot be accepted because it is incompatible with an active order (" + batchCheck.reason() + ")"
            );
        }
        if (batchCheck.isBatched()) {
            metrics.recordBatchAccepted();
        }

        int currentAssigned = rider.getAssignedOrderCount() != null ? rider.getAssignedOrderCount() : 0;
        int nextAssigned = currentAssigned + 1;
        rider.setAssignedOrderCount(nextAssigned);
        boolean becameBusy = !rider.hasRemainingCapacity();
        if (becameBusy) {
            rider.setAvailabilityStatus(RiderAvailabilityStatus.BUSY);
        }
        riderRepository.saveAndFlush(rider);

        offer.setStatus(DispatchOfferStatus.ACCEPTED);
        offer.setRespondedAt(now);
        offerRepository.saveAndFlush(offer);

        order.setAssignedRider(rider);
        order.setAssignedAt(now);
        orderRepository.saveAndFlush(order);

        workflow.setStatus(DispatchWorkflowStatus.ASSIGNED);
        workflow.setAssignedRider(rider);
        workflow.setNextRetryAt(null);
        workflow.setLastFailureReason(null);
        workflowRepository.saveAndFlush(workflow);

        historyRepository.save(new DispatchHistory(
                workflow,
                order,
                offer.getId(),
                rider.getId(),
                DispatchHistoryEventType.OFFER_ACCEPTED,
                "Offer accepted atomically by rider"
        ));

        eventPublisher.publishEvent(new RiderAssignedEvent(
                order.getId(),
                rider.getId(),
                order.getStatus(),
                order.getRestaurant().getLatitude(),
                order.getRestaurant().getLongitude(),
                order.getDeliveryLatitude(),
                order.getDeliveryLongitude(),
                now
        ));

        RiderOfferActionResponse response = new RiderOfferActionResponse(
                offer.getId(),
                order.getId(),
                rider.getId(),
                DispatchOfferStatus.ACCEPTED,
                order.getStatus(),
                now
        );
        return new AcceptanceCommitResult(response, becameBusy, nextAssigned);
    }

    private void validatePendingNotExpired(DispatchOffer offer, Instant now) {
        if (offer.getStatus() == DispatchOfferStatus.EXPIRED) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException(ErrorCode.OFFER_EXPIRED, "Dispatch offer has expired");
        }
        if (offer.getStatus() != DispatchOfferStatus.PENDING) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException(
                    "Dispatch offer is no longer pending (current status: " + offer.getStatus() + ")"
            );
        }
        if (!now.isBefore(offer.getExpiresAt())) {
            metrics.recordAssignmentConflict();
            throw new DispatchConflictException(
                    ErrorCode.OFFER_EXPIRED,
                    "Dispatch offer expired at " + offer.getExpiresAt()
            );
        }
    }

    private Rider authorizeCallerRider(UUID pathRiderId, UserPrincipal principal) {
        if (principal == null || principal.getRole() != Role.RIDER) {
            throw new ForbiddenOperationException("Only an authenticated rider may access rider offers");
        }
        Rider callerRider = riderRepository.findWithUserByUserId(principal.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Rider profile not found"));
        if (!callerRider.getId().equals(pathRiderId)) {
            throw new ForbiddenOperationException("Riders are only permitted to access their own offers");
        }
        if (!callerRider.isActive() || !callerRider.getUser().isActive()) {
            throw new ForbiddenOperationException("Inactive rider cannot access dispatch offers");
        }
        return callerRider;
    }

    private PendingRiderOfferDto toPendingOfferDto(DispatchOffer offer) {
        Order order = offer.getOrder();
        Restaurant restaurant = order.getRestaurant();
        return new PendingRiderOfferDto(
                offer.getId(),
                order.getId(),
                offer.getRider().getId(),
                restaurant.getId(),
                restaurant.getName(),
                restaurant.getLatitude(),
                restaurant.getLongitude(),
                order.getDeliveryLatitude(),
                order.getDeliveryLongitude(),
                offer.getStatus(),
                offer.getAttemptNumber(),
                offer.getCreatedAt(),
                offer.getExpiresAt()
        );
    }

    private void syncRedisAvailabilitySafely(UUID riderId, RiderAvailabilityStatus newStatus) {
        try {
            riderLocationStore.getLastSeen(riderId).ifPresent(lastSeen -> {
                if (lastSeen.isAfter(Instant.now(clock).minusSeconds(riderLocationProperties.maxAgeSeconds()))) {
                    riderLocationStore.updateAvailabilityOnly(riderId, newStatus);
                }
            });
        } catch (ServiceUnavailableException ex) {
            log.warn("Could not update Redis availability to {} for riderId={}: {}",
                    newStatus, riderId, ex.getMessage());
        }
    }

    private record AuthorizedOfferPreview(UUID riderId, UUID orderId) {
    }

    private record AcceptanceCommitResult(RiderOfferActionResponse response, boolean becameBusy, int assignedCount) {
    }
}
