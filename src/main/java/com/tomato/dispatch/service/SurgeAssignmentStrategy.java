package com.tomato.dispatch.service;

import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.metrics.DispatchMetrics;
import com.tomato.order.repository.OrderRepository;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.service.RiderLocationQueryService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Demand-to-supply aware rider assignment strategy (zero customer pricing changes).
 * Disabled by default (DISPATCH_SURGE_ENABLED=false) and preserves exact nearest-distance
 * ordering whenever disabled or local demand/supply stays below threshold.
 * Runs strictly outside DB locks and falls back cleanly to baseline ordering on failure.
 */
@Service
public class SurgeAssignmentStrategy {

    private static final Logger log = LoggerFactory.getLogger(SurgeAssignmentStrategy.class);
    private static final double KM_PER_DEGREE_LAT = 111.0;
    private static final double MAX_GEO_RADIUS_KM = 500.0;

    private final OrderRepository orderRepository;
    private final RiderLocationQueryService riderLocationQueryService;
    private final DispatchProperties properties;
    private final DispatchMetrics metrics;

    public SurgeAssignmentStrategy(
            OrderRepository orderRepository,
            RiderLocationQueryService riderLocationQueryService,
            DispatchProperties properties,
            DispatchMetrics metrics
    ) {
        this.orderRepository = orderRepository;
        this.riderLocationQueryService = riderLocationQueryService;
        this.properties = properties;
        this.metrics = metrics;
    }

    public List<NearbyRiderCandidate> selectAndRankCandidates(
            double restaurantLat,
            double restaurantLng,
            double baseRadiusKm,
            List<NearbyRiderCandidate> initialNearby,
            int fetchLimit
    ) {
        DispatchProperties.SurgeProperties surge = properties.surge();
        if (surge == null || !surge.enabled()) {
            return initialNearby;
        }

        try {
            double latDelta = baseRadiusKm / KM_PER_DEGREE_LAT;
            double cosLat = Math.max(0.01, Math.cos(Math.toRadians(restaurantLat)));
            double lngDelta = baseRadiusKm / (KM_PER_DEGREE_LAT * cosLat);
            double minLat = Math.max(-90.0, restaurantLat - latDelta);
            double maxLat = Math.min(90.0, restaurantLat + latDelta);
            double minLng = Math.max(-180.0, restaurantLng - lngDelta);
            double maxLng = Math.min(180.0, restaurantLng + lngDelta);

            long demand = orderRepository.countUnassignedReadyOrdersInBoundingBox(minLat, maxLat, minLng, maxLng);
            int supply = initialNearby.size();
            double ratio = supply == 0 ? (double) demand : (double) demand / supply;
            boolean surgeActive = demand > 0 && (supply == 0 || ratio >= surge.demandSupplyThreshold());
            if (!surgeActive) {
                return initialNearby;
            }

            metrics.recordSurgeActivation();
            List<NearbyRiderCandidate> workingCandidates = initialNearby;
            double expandedRadiusKm = Math.min(
                    MAX_GEO_RADIUS_KM,
                    Math.min(baseRadiusKm * surge.maxRadiusMultiplier(), baseRadiusKm * Math.max(1.0, ratio))
            );
            if (expandedRadiusKm > baseRadiusKm + 0.01) {
                try {
                    List<NearbyRiderCandidate> expanded = riderLocationQueryService.findNearbyAvailableRiders(
                            restaurantLat,
                            restaurantLng,
                            expandedRadiusKm,
                            fetchLimit
                    );
                    if (!expanded.isEmpty()) {
                        workingCandidates = expanded;
                    }
                } catch (RuntimeException expandEx) {
                    metrics.recordSurgeFallback();
                    log.warn("Surge radius expansion failed ({}); continuing with baseline candidates",
                            expandEx.getClass().getSimpleName());
                }
            }

            double loadPenaltyKm = Math.max(0.0, surge.loadBalancePenaltyKmPerAssignedOrder());
            List<NearbyRiderCandidate> ranked = new ArrayList<>(workingCandidates);
            ranked.sort(Comparator
                    .comparingDouble((NearbyRiderCandidate c) ->
                            c.distanceKm() + (c.assignedOrderCount() * loadPenaltyKm))
                    .thenComparingDouble(NearbyRiderCandidate::distanceKm)
                    .thenComparing(
                            (NearbyRiderCandidate c) -> c.lastSeenAt() != null ? c.lastSeenAt() : Instant.EPOCH,
                            Comparator.reverseOrder()
                    )
                    .thenComparing(NearbyRiderCandidate::riderId));
            return ranked;
        } catch (RuntimeException ex) {
            metrics.recordSurgeFallback();
            log.warn("Surge evaluation failed ({}); falling back to baseline distance ordering",
                    ex.getClass().getSimpleName());
            return initialNearby;
        }
    }
}
