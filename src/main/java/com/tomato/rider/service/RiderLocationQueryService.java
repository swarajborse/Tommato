package com.tomato.rider.service;

import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.dto.RiderLocationSnapshot;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Clean module query boundary for retrieving rider live coordinates and dispatch candidates
 * without exposing Redis internals to Phase 5 consumers.
 */
public interface RiderLocationQueryService {

    Optional<RiderLocationSnapshot> getLatestLocation(UUID riderId);

    boolean isRiderOnline(UUID riderId);

    List<NearbyRiderCandidate> findNearbyAvailableRiders(double latitude, double longitude);

    List<NearbyRiderCandidate> findNearbyAvailableRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    );
}
