package com.tomato.tracking.service;

import com.tomato.order.enums.OrderStatus;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * InitialCommit 1 fallback ETA strategy prior to full Haversine calculation in Commit 2.
 */
@Component
public class BaselineTrackingEtaCalculator implements TrackingEtaCalculator {

    @Override
    public TrackingEtaDto calculateEta(TrackedOrderState orderState, RiderLocationSnapshot riderLocation, Instant now) {
        if (orderState.orderStatus() == OrderStatus.DELIVERED || orderState.orderStatus() == OrderStatus.CANCELLED) {
            return TrackingEtaDto.unavailable(now, "Order is already in terminal state");
        }
        if (orderState.assignedRiderId() == null) {
            return TrackingEtaDto.unavailable(now, "Awaiting rider assignment");
        }
        if (riderLocation == null || !riderLocation.online()) {
            return TrackingEtaDto.unavailable(now, "Live rider location is unavailable or stale");
        }
        return TrackingEtaDto.unavailable(now, "ETA calculation pending activation");
    }
}
