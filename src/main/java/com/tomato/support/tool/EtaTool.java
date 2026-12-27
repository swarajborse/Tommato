package com.tomato.support.tool;

import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.support.dto.EtaToolResult;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.RiderLocationResult;
import com.tomato.support.metrics.SupportMetrics;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.service.TrackingEtaCalculator;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class EtaTool {

    public static final String TOOL_NAME = "eta_calculation";

    private final TrackingEtaCalculator etaCalculator;
    private final OrderTrackingService orderTrackingService;
    private final SupportMetrics metrics;
    private final Clock clock;

    public EtaTool(
            TrackingEtaCalculator etaCalculator,
            OrderTrackingService orderTrackingService,
            SupportMetrics metrics,
            Clock clock
    ) {
        this.etaCalculator = etaCalculator;
        this.orderTrackingService = orderTrackingService;
        this.metrics = metrics;
        this.clock = clock;
    }

    public EtaToolResult execute(OrderLookupResult order, RiderLocationResult location) {
        if (order == null) {
            throw new IllegalArgumentException("Order lookup result is required for ETA calculation");
        }
        metrics.recordToolCall(TOOL_NAME);

        Instant now = Instant.now(clock);
        TrackedOrderState orderState = new TrackedOrderState(
                order.orderId(),
                order.status(),
                order.assignedRiderId(),
                order.restaurantLatitude(),
                order.restaurantLongitude(),
                order.deliveryLatitude(),
                order.deliveryLongitude()
        );

        RiderLocationSnapshot snapshot = null;
        boolean freshLocation = location != null
                && location.riderAssigned()
                && location.online()
                && location.latitude() != null
                && location.longitude() != null;
        if (freshLocation) {
            snapshot = new RiderLocationSnapshot(
                    location.riderId(),
                    location.latitude(),
                    location.longitude(),
                    location.lastSeenAt(),
                    RiderAvailabilityStatus.AVAILABLE,
                    true
            );
        }

        List<TrackedOrderState> siblings = order.assignedRiderId() != null
                ? orderTrackingService.getActiveSiblingOrderStates(order.assignedRiderId(), order.orderId())
                : List.of();
        TrackingEtaDto eta = etaCalculator.calculateEta(orderState, siblings, snapshot, now);
        return new EtaToolResult(
                eta.available(),
                eta.minutes(),
                eta.distanceKm(),
                eta.isEstimate(),
                eta.calculatedAt(),
                freshLocation,
                eta.reason()
        );
    }
}
