package com.tomato.tracking.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackedRiderDto;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.dto.TrackingSnapshotResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class OrderTrackingService {

    private static final Logger log = LoggerFactory.getLogger(OrderTrackingService.class);
    private static final String RECOVERY_MODE_SNAPSHOT = "LATEST_SNAPSHOT";
    private static final List<OrderStatus> ACTIVE_BATCH_STATUSES =
            List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final OrderRepository orderRepository;
    private final OrderTrackingAuthorizationService authorizationService;
    private final RiderLocationQueryService riderLocationQueryService;
    private final TrackingEtaCalculator etaCalculator;
    private final TrackingRouter trackingRouter;
    private final TrackingProperties trackingProperties;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public OrderTrackingService(
            OrderRepository orderRepository,
            OrderTrackingAuthorizationService authorizationService,
            RiderLocationQueryService riderLocationQueryService,
            TrackingEtaCalculator etaCalculator,
            TrackingRouter trackingRouter,
            TrackingProperties trackingProperties,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.authorizationService = authorizationService;
        this.riderLocationQueryService = riderLocationQueryService;
        this.etaCalculator = etaCalculator;
        this.trackingRouter = trackingRouter;
        this.trackingProperties = trackingProperties;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public SseEmitter openTrackingStream(
            UUID orderId,
            String lastEventIdHeader,
            UserPrincipal principal
    ) {
        authorizationService.assertRoleAllowedToAttemptTracking(principal);

        // Read committed order state (and any batched sibling order on the same rider) in one short
        // read-only transaction closed before opening SSE I/O.
        TrackingReadBundle bundle = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            Order order = orderRepository.findWithTrackingAssociationsById(orderId)
                    .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
            authorizationService.authorizeOrderTrackingAccess(order, principal);
            TrackedOrderState target = toTrackedOrderState(order);
            List<TrackedOrderState> siblings = List.of();
            if (target.assignedRiderId() != null && !isTerminal(target.orderStatus())) {
                siblings = orderRepository
                        .findByAssignedRiderIdAndStatusIn(target.assignedRiderId(), ACTIVE_BATCH_STATUSES)
                        .stream()
                        .filter(o -> !o.getId().equals(orderId))
                        .map(this::toTrackedOrderState)
                        .toList();
            }
            return new TrackingReadBundle(target, siblings);
        });
        if (bundle == null) {
            throw new IllegalStateException("Failed to load tracking order state");
        }
        TrackedOrderState orderState = bundle.target();

        Instant now = Instant.now(clock);
        RiderLocationSnapshot riderLocation = loadRiderLocationSafely(orderState.assignedRiderId());
        TrackedRiderDto riderDto = buildTrackedRiderDto(orderState.assignedRiderId(), riderLocation);
        TrackingEtaDto etaDto = etaCalculator.calculateEta(orderState, bundle.siblings(), riderLocation, now);

        long lastClientSequence = parseLastEventSequence(orderId, lastEventIdHeader);
        long snapshotSequence = trackingRouter.nextSequence(orderId, lastClientSequence);
        String snapshotEventId = InMemoryTrackingRouter.formatEventId(orderId, snapshotSequence);

        TrackingSnapshotResponse snapshot = new TrackingSnapshotResponse(
                snapshotEventId,
                snapshotSequence,
                orderState.orderId(),
                orderState.orderStatus(),
                riderDto,
                etaDto,
                RECOVERY_MODE_SNAPSHOT,
                now
        );

        TrackingRouter.SubscriptionSession session = trackingRouter.openSubscription(
                orderId,
                lastClientSequence,
                trackingProperties.sse().timeoutMs()
        );

        boolean delivered = trackingRouter.deliverToSession(
                session,
                "snapshot",
                snapshotEventId,
                snapshotSequence,
                snapshot
        );
        if (!delivered) {
            throw new ServiceUnavailableException("Unable to deliver initial tracking snapshot");
        }

        if (isTerminal(orderState.orderStatus())) {
            trackingRouter.completeSession(session);
        }

        return session.emitter();
    }

    public static long parseLastEventSequence(UUID orderId, String lastEventIdHeader) {
        if (!StringUtils.hasText(lastEventIdHeader)) {
            return 0L;
        }
        String trimmed = lastEventIdHeader.trim();
        String expectedPrefix = orderId + ":";
        if (trimmed.startsWith(expectedPrefix)) {
            trimmed = trimmed.substring(expectedPrefix.length());
        } else if (trimmed.contains(":")) {
            return 0L;
        }
        try {
            long parsed = Long.parseLong(trimmed);
            return Math.max(0L, parsed);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private RiderLocationSnapshot loadRiderLocationSafely(UUID assignedRiderId) {
        if (assignedRiderId == null) {
            return null;
        }
        try {
            Optional<RiderLocationSnapshot> snapshot = riderLocationQueryService.getLatestLocation(assignedRiderId);
            return snapshot.orElse(null);
        } catch (ServiceUnavailableException ex) {
            log.warn("Redis unavailable while building tracking snapshot for riderId={}: {}",
                    assignedRiderId, ex.getMessage());
            return null;
        }
    }

    private TrackedRiderDto buildTrackedRiderDto(UUID assignedRiderId, RiderLocationSnapshot location) {
        if (assignedRiderId == null) {
            return null;
        }
        if (location == null || !location.online()) {
            return new TrackedRiderDto(assignedRiderId, null, null, false, null);
        }
        return new TrackedRiderDto(
                assignedRiderId,
                location.latitude(),
                location.longitude(),
                true,
                location.lastSeenAt()
        );
    }

    public List<TrackedOrderState> getActiveSiblingOrderStates(UUID riderId, UUID excludeOrderId) {
        if (riderId == null) {
            return List.of();
        }
        List<TrackedOrderState> result = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            return orderRepository.findByAssignedRiderIdAndStatusIn(riderId, ACTIVE_BATCH_STATUSES)
                    .stream()
                    .filter(o -> !o.getId().equals(excludeOrderId))
                    .map(this::toTrackedOrderState)
                    .toList();
        });
        return result != null ? result : List.of();
    }

    private TrackedOrderState toTrackedOrderState(Order order) {
        return new TrackedOrderState(
                order.getId(),
                order.getStatus(),
                order.getAssignedRider() != null ? order.getAssignedRider().getId() : null,
                order.getRestaurant().getLatitude(),
                order.getRestaurant().getLongitude(),
                order.getDeliveryLatitude(),
                order.getDeliveryLongitude(),
                order.getAssignedAt()
        );
    }

    private boolean isTerminal(OrderStatus status) {
        return status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED;
    }

    private record TrackingReadBundle(TrackedOrderState target, List<TrackedOrderState> siblings) {
    }
}
