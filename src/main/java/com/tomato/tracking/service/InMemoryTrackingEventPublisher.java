package com.tomato.tracking.service;

import com.tomato.common.event.OrderStatusChangedEvent;
import com.tomato.common.event.RiderAssignedEvent;
import com.tomato.common.event.RiderLocationUpdatedEvent;
import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.tracking.dto.EtaUpdateTrackingPayload;
import com.tomato.tracking.dto.OrderStatusTrackingPayload;
import com.tomato.tracking.dto.RiderAssignedTrackingPayload;
import com.tomato.tracking.dto.RiderLocationTrackingPayload;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.metrics.TrackingMetrics;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InMemoryTrackingEventPublisher implements TrackingEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(InMemoryTrackingEventPublisher.class);
    private static final int MAX_TRACKED_STATUS_ENTRIES = 10_000;
    private static final List<OrderStatus> ACTIVE_LOCATION_TRACKABLE_STATUSES =
            List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final Map<UUID, OrderStatus> lastBroadcastStatus = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, OrderStatus> eldest) {
                    return size() > MAX_TRACKED_STATUS_ENTRIES;
                }
            }
    );

    private final TrackingRouter trackingRouter;
    private final OrderRepository orderRepository;
    private final RiderLocationQueryService riderLocationQueryService;
    private final TrackingEtaCalculator etaCalculator;
    private final TrackingMetrics metrics;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public InMemoryTrackingEventPublisher(
            TrackingRouter trackingRouter,
            OrderRepository orderRepository,
            RiderLocationQueryService riderLocationQueryService,
            TrackingEtaCalculator etaCalculator,
            TrackingMetrics metrics,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.trackingRouter = trackingRouter;
        this.orderRepository = orderRepository;
        this.riderLocationQueryService = riderLocationQueryService;
        this.etaCalculator = etaCalculator;
        this.metrics = metrics;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    @Override
    public void publishOrderStatusChanged(OrderStatusChangedEvent event) {
        UUID orderId = event.orderId();
        OrderStatus previousBroadcast = lastBroadcastStatus.get(orderId);
        if (previousBroadcast == event.newStatus()) {
            log.debug("Suppressing duplicate tracking status event for orderId={} status={}",
                    orderId, event.newStatus());
            return;
        }
        lastBroadcastStatus.put(orderId, event.newStatus());

        if (!trackingRouter.hasSubscribersForOrder(orderId)) {
            return;
        }

        Instant timestamp = event.occurredAt() != null ? event.occurredAt() : Instant.now(clock);
        long statusSeq = trackingRouter.nextSequence(orderId, 0L);
        String statusEventId = InMemoryTrackingRouter.formatEventId(orderId, statusSeq);
        OrderStatusTrackingPayload statusPayload = new OrderStatusTrackingPayload(
                statusEventId,
                statusSeq,
                orderId,
                event.newStatus(),
                event.reason(),
                timestamp
        );

        if (event.newStatus() == OrderStatus.DELIVERED || event.newStatus() == OrderStatus.CANCELLED) {
            String terminalEventName = event.newStatus() == OrderStatus.DELIVERED
                    ? "order_delivered"
                    : "order_cancelled";
            long terminalSeq = trackingRouter.nextSequence(orderId, statusSeq);
            String terminalEventId = InMemoryTrackingRouter.formatEventId(orderId, terminalSeq);
            OrderStatusTrackingPayload terminalPayload = new OrderStatusTrackingPayload(
                    terminalEventId,
                    terminalSeq,
                    orderId,
                    event.newStatus(),
                    event.reason(),
                    timestamp
            );
            trackingRouter.broadcastToOrderWithTerminalCompletion(
                    orderId,
                    "order_status",
                    statusEventId,
                    statusSeq,
                    statusPayload,
                    terminalEventName,
                    terminalEventId,
                    terminalSeq,
                    terminalPayload
            );
            return;
        }

        trackingRouter.broadcastToOrder(orderId, "order_status", statusEventId, statusSeq, statusPayload);

        if (event.newStatus() == OrderStatus.PICKED_UP && event.assignedRiderId() != null) {
            RiderLocationSnapshot liveLoc = loadRiderLocationSafely(event.assignedRiderId());
            if (liveLoc != null && liveLoc.online()) {
                TrackedOrderState state = new TrackedOrderState(
                        orderId,
                        event.newStatus(),
                        event.assignedRiderId(),
                        event.restaurantLatitude(),
                        event.restaurantLongitude(),
                        event.deliveryLatitude(),
                        event.deliveryLongitude()
                );
                TrackingEtaDto eta = etaCalculator.calculateEta(state, liveLoc, timestamp);
                emitEtaUpdate(orderId, eta);
            }
        }
    }

    @Override
    public void publishRiderAssigned(RiderAssignedEvent event) {
        UUID orderId = event.orderId();
        if (!trackingRouter.hasSubscribersForOrder(orderId)) {
            return;
        }

        Instant now = Instant.now(clock);
        RiderLocationSnapshot liveLocation = loadRiderLocationSafely(event.riderId());
        TrackedOrderState state = new TrackedOrderState(
                orderId,
                event.orderStatus(),
                event.riderId(),
                event.restaurantLatitude(),
                event.restaurantLongitude(),
                event.deliveryLatitude(),
                event.deliveryLongitude()
        );
        TrackingEtaDto eta = etaCalculator.calculateEta(state, liveLocation, now);

        long assignSeq = trackingRouter.nextSequence(orderId, 0L);
        String assignEventId = InMemoryTrackingRouter.formatEventId(orderId, assignSeq);
        RiderAssignedTrackingPayload assignPayload = new RiderAssignedTrackingPayload(
                assignEventId,
                assignSeq,
                orderId,
                event.riderId(),
                event.assignedAt() != null ? event.assignedAt() : now,
                eta,
                now
        );
        trackingRouter.broadcastToOrder(orderId, "rider_assigned", assignEventId, assignSeq, assignPayload);

        if (liveLocation != null && liveLocation.online()) {
            long locSeq = trackingRouter.nextSequence(orderId, assignSeq);
            String locEventId = InMemoryTrackingRouter.formatEventId(orderId, locSeq);
            RiderLocationTrackingPayload locPayload = new RiderLocationTrackingPayload(
                    locEventId,
                    locSeq,
                    orderId,
                    event.riderId(),
                    liveLocation.latitude(),
                    liveLocation.longitude(),
                    liveLocation.lastSeenAt()
            );
            trackingRouter.broadcastToOrder(orderId, "rider_location", locEventId, locSeq, locPayload);
        }

        emitEtaUpdate(orderId, eta);
    }

    @Override
    public void publishRiderLocationUpdate(RiderLocationUpdatedEvent event) {
        if (!trackingRouter.hasAnySubscribers()) {
            return;
        }

        List<TrackedOrderState> activeOrders = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            List<Order> orders = orderRepository.findByAssignedRiderIdAndStatusIn(
                    event.riderId(),
                    ACTIVE_LOCATION_TRACKABLE_STATUSES
            );
            return orders.stream()
                    .map(o -> new TrackedOrderState(
                            o.getId(),
                            o.getStatus(),
                            event.riderId(),
                            o.getRestaurant().getLatitude(),
                            o.getRestaurant().getLongitude(),
                            o.getDeliveryLatitude(),
                            o.getDeliveryLongitude()
                    ))
                    .toList();
        });
        if (activeOrders == null || activeOrders.isEmpty()) {
            return;
        }

        Instant calculatedAt = event.updatedAt() != null ? event.updatedAt() : Instant.now(clock);
        RiderLocationSnapshot freshLocation = new RiderLocationSnapshot(
                event.riderId(),
                event.latitude(),
                event.longitude(),
                calculatedAt,
                RiderAvailabilityStatus.AVAILABLE,
                true
        );

        for (TrackedOrderState orderState : activeOrders) {
            UUID orderId = orderState.orderId();
            if (!trackingRouter.hasSubscribersForOrder(orderId)) {
                continue;
            }

            metrics.recordLocationEvent();
            long locSeq = trackingRouter.nextSequence(orderId, 0L);
            String locEventId = InMemoryTrackingRouter.formatEventId(orderId, locSeq);
            RiderLocationTrackingPayload locPayload = new RiderLocationTrackingPayload(
                    locEventId,
                    locSeq,
                    orderId,
                    event.riderId(),
                    event.latitude(),
                    event.longitude(),
                    calculatedAt
            );
            trackingRouter.broadcastToOrder(orderId, "rider_location", locEventId, locSeq, locPayload);

            TrackingEtaDto eta = etaCalculator.calculateEta(orderState, freshLocation, calculatedAt);
            emitEtaUpdate(orderId, eta);
        }
    }

    private void emitEtaUpdate(UUID orderId, TrackingEtaDto eta) {
        long etaSeq = trackingRouter.nextSequence(orderId, 0L);
        String etaEventId = InMemoryTrackingRouter.formatEventId(orderId, etaSeq);
        EtaUpdateTrackingPayload etaPayload = new EtaUpdateTrackingPayload(
                etaEventId,
                etaSeq,
                orderId,
                eta.minutes(),
                eta.available(),
                eta.distanceKm(),
                eta.isEstimate(),
                eta.calculatedAt(),
                eta.reason()
        );
        trackingRouter.broadcastToOrder(orderId, "eta_update", etaEventId, etaSeq, etaPayload);
    }

    private RiderLocationSnapshot loadRiderLocationSafely(UUID riderId) {
        try {
            return riderLocationQueryService.getLatestLocation(riderId).orElse(null);
        } catch (ServiceUnavailableException ex) {
            log.warn("Redis unavailable while enriching tracking event for riderId={}: {}",
                    riderId, ex.getMessage());
            return null;
        }
    }
}
