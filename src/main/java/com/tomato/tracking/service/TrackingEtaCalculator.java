package com.tomato.tracking.service;

import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import java.time.Instant;
import java.util.List;

/**
 * Calculates explainable estimated arrival times from live rider coordinates,
 * restaurant location, destination coordinates, order status, and any sibling
 * active orders batched onto the same rider.
 */
public interface TrackingEtaCalculator {

    TrackingEtaDto calculateEta(TrackedOrderState orderState, RiderLocationSnapshot riderLocation, Instant now);

    default TrackingEtaDto calculateEta(
            TrackedOrderState orderState,
            List<TrackedOrderState> otherActiveOrders,
            RiderLocationSnapshot riderLocation,
            Instant now
    ) {
        return calculateEta(orderState, riderLocation, now);
    }
}
