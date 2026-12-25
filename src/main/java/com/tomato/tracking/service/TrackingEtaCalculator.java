package com.tomato.tracking.service;

import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import java.time.Instant;

/**
 * Calculates explainable estimated arrival times from live rider coordinates,
 * restaurant location, destination coordinates, and order status.
 */
public interface TrackingEtaCalculator {

    TrackingEtaDto calculateEta(TrackedOrderState orderState, RiderLocationSnapshot riderLocation, Instant now);
}
