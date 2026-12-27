package com.tomato.tracking.service;

import com.tomato.common.geo.GeoDistance;
import com.tomato.order.enums.OrderStatus;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.metrics.TrackingMetrics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Computes explainable estimated arrival times (ETA) using the Haversine distance
 * formula, configurable travel speed, order-stage-aware leg/buffer rules, and
 * deterministic stop ordering when a rider carries up to 2 batched orders.
 */
@Service
public class EtaCalculationService implements TrackingEtaCalculator {

    private static final double SAME_RESTAURANT_THRESHOLD_KM = 0.05;

    private final TrackingProperties trackingProperties;
    private final TrackingMetrics metrics;

    public EtaCalculationService(TrackingProperties trackingProperties, TrackingMetrics metrics) {
        this.trackingProperties = trackingProperties;
        this.metrics = metrics;
    }

    @Override
    public TrackingEtaDto calculateEta(TrackedOrderState orderState, RiderLocationSnapshot riderLocation, Instant now) {
        return calculateEta(orderState, List.of(), riderLocation, now);
    }

    @Override
    public TrackingEtaDto calculateEta(
            TrackedOrderState orderState,
            List<TrackedOrderState> otherActiveOrders,
            RiderLocationSnapshot riderLocation,
            Instant now
    ) {
        if (orderState == null) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Order state unavailable");
        }

        OrderStatus status = orderState.orderStatus();
        if (status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED) {
            return TrackingEtaDto.unavailable(now, "Order is already in terminal state");
        }
        if (orderState.assignedRiderId() == null) {
            return TrackingEtaDto.unavailable(now, "Awaiting rider assignment");
        }

        TrackingProperties.EtaProperties etaProps = trackingProperties.eta();
        if (etaProps == null
                || !Double.isFinite(etaProps.averageSpeedKmh())
                || !Double.isFinite(etaProps.minimumSpeedKmh())
                || etaProps.averageSpeedKmh() <= 0.0
                || etaProps.minimumSpeedKmh() <= 0.0
                || etaProps.pickupBufferMinutes() < 0) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Invalid ETA speed configuration");
        }

        if (riderLocation == null
                || !riderLocation.online()
                || !GeoDistance.isValidCoordinate(riderLocation.latitude(), riderLocation.longitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Live rider location is unavailable or stale");
        }

        if (!GeoDistance.isValidCoordinate(orderState.deliveryLatitude(), orderState.deliveryLongitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Delivery coordinates unavailable");
        }

        double effectiveSpeedKmh = Math.max(etaProps.averageSpeedKmh(), etaProps.minimumSpeedKmh());
        int pickupBuffer = Math.max(0, etaProps.pickupBufferMinutes());

        List<TrackedOrderState> validPeers = filterValidBatchPeers(orderState, otherActiveOrders);
        if (validPeers.isEmpty()) {
            return calculateSingleOrderEta(orderState, riderLocation, effectiveSpeedKmh, pickupBuffer, now);
        }
        return calculateBatchedEta(orderState, validPeers, riderLocation, effectiveSpeedKmh, pickupBuffer, now);
    }

    public double calculateDistanceKm(double lat1, double lng1, double lat2, double lng2) {
        return GeoDistance.haversineKm(lat1, lng1, lat2, lng2);
    }

    private TrackingEtaDto calculateSingleOrderEta(
            TrackedOrderState orderState,
            RiderLocationSnapshot riderLocation,
            double effectiveSpeedKmh,
            int pickupBuffer,
            Instant now
    ) {
        double riderLat = riderLocation.latitude();
        double riderLng = riderLocation.longitude();
        double delivLat = orderState.deliveryLatitude();
        double delivLng = orderState.deliveryLongitude();

        if (orderState.orderStatus() == OrderStatus.PICKED_UP) {
            double distanceKm = round2(GeoDistance.haversineKm(riderLat, riderLng, delivLat, delivLng));
            double travelMinutes = (distanceKm / effectiveSpeedKmh) * 60.0;
            int etaMinutes = distanceKm < 0.01 ? 0 : Math.max(1, (int) Math.ceil(travelMinutes));
            return TrackingEtaDto.available(etaMinutes, distanceKm, now);
        }

        if (!GeoDistance.isValidCoordinate(orderState.restaurantLatitude(), orderState.restaurantLongitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Restaurant coordinates unavailable");
        }

        double restLat = orderState.restaurantLatitude();
        double restLng = orderState.restaurantLongitude();
        double toRestaurantKm = GeoDistance.haversineKm(riderLat, riderLng, restLat, restLng);
        double toDeliveryKm = GeoDistance.haversineKm(restLat, restLng, delivLat, delivLng);
        double totalDistanceKm = round2(toRestaurantKm + toDeliveryKm);

        double travelMinutes = (totalDistanceKm / effectiveSpeedKmh) * 60.0 + pickupBuffer;
        int etaMinutes = (totalDistanceKm < 0.01 && pickupBuffer == 0)
                ? 0
                : Math.max(1, (int) Math.ceil(travelMinutes));
        return TrackingEtaDto.available(etaMinutes, totalDistanceKm, now);
    }

    /**
     * Deterministic batched stop sequence:
     * 1) Pick up all READY orders in (assignedAt, orderId) order; add pickupBuffer once per distinct
     *    restaurant stop (> 50 m apart).
     * 2) Drop off all active orders greedily nearest-next from the last stop; stop accumulating legs
     *    as soon as the target order's drop-off is reached.
     */
    private TrackingEtaDto calculateBatchedEta(
            TrackedOrderState target,
            List<TrackedOrderState> peers,
            RiderLocationSnapshot riderLocation,
            double effectiveSpeedKmh,
            int pickupBuffer,
            Instant now
    ) {
        if (target.orderStatus() == OrderStatus.READY
                && !GeoDistance.isValidCoordinate(target.restaurantLatitude(), target.restaurantLongitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Restaurant coordinates unavailable");
        }

        Comparator<TrackedOrderState> assignmentOrder = Comparator
                .comparing(TrackedOrderState::assignedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TrackedOrderState::orderId);

        List<TrackedOrderState> routeOrders = new ArrayList<>(peers.size() + 1);
        routeOrders.add(target);
        routeOrders.addAll(peers);
        routeOrders.sort(assignmentOrder);

        double curLat = riderLocation.latitude();
        double curLng = riderLocation.longitude();
        double totalDistanceKm = 0.0;
        int totalPickupBufferMinutes = 0;
        Double lastPickupLat = null;
        Double lastPickupLng = null;

        for (TrackedOrderState stop : routeOrders) {
            if (stop.orderStatus() != OrderStatus.READY) {
                continue;
            }
            if (!GeoDistance.isValidCoordinate(stop.restaurantLatitude(), stop.restaurantLongitude())) {
                continue;
            }
            boolean distinctRestaurant = lastPickupLat == null
                    || GeoDistance.haversineKm(lastPickupLat, lastPickupLng,
                            stop.restaurantLatitude(), stop.restaurantLongitude()) > SAME_RESTAURANT_THRESHOLD_KM;
            totalDistanceKm += GeoDistance.haversineKm(curLat, curLng, stop.restaurantLatitude(), stop.restaurantLongitude());
            if (distinctRestaurant) {
                totalPickupBufferMinutes += pickupBuffer;
            }
            curLat = stop.restaurantLatitude();
            curLng = stop.restaurantLongitude();
            lastPickupLat = curLat;
            lastPickupLng = curLng;
        }

        List<TrackedOrderState> pendingDropoffs = new ArrayList<>(routeOrders);
        while (!pendingDropoffs.isEmpty()) {
            double refLat = curLat;
            double refLng = curLng;
            TrackedOrderState nextDrop = pendingDropoffs.stream()
                    .min(Comparator
                            .comparingDouble((TrackedOrderState o) ->
                                    GeoDistance.haversineKm(refLat, refLng, o.deliveryLatitude(), o.deliveryLongitude()))
                            .thenComparing(assignmentOrder))
                    .orElseThrow();
            totalDistanceKm += GeoDistance.haversineKm(
                    curLat, curLng, nextDrop.deliveryLatitude(), nextDrop.deliveryLongitude());
            curLat = nextDrop.deliveryLatitude();
            curLng = nextDrop.deliveryLongitude();
            pendingDropoffs.remove(nextDrop);
            if (nextDrop.orderId().equals(target.orderId())) {
                break;
            }
        }

        double roundedDistanceKm = round2(totalDistanceKm);
        double travelMinutes = (roundedDistanceKm / effectiveSpeedKmh) * 60.0 + totalPickupBufferMinutes;
        int etaMinutes = (roundedDistanceKm < 0.01 && totalPickupBufferMinutes == 0)
                ? 0
                : Math.max(1, (int) Math.ceil(travelMinutes));
        return TrackingEtaDto.available(etaMinutes, roundedDistanceKm, now);
    }

    private List<TrackedOrderState> filterValidBatchPeers(
            TrackedOrderState target,
            List<TrackedOrderState> otherActiveOrders
    ) {
        if (otherActiveOrders == null || otherActiveOrders.isEmpty()) {
            return List.of();
        }
        Map<UUID, TrackedOrderState> unique = new LinkedHashMap<>();
        for (TrackedOrderState peer : otherActiveOrders) {
            if (peer == null || peer.orderId().equals(target.orderId())) {
                continue;
            }
            if (peer.orderStatus() != OrderStatus.READY && peer.orderStatus() != OrderStatus.PICKED_UP) {
                continue;
            }
            if (!GeoDistance.isValidCoordinate(peer.deliveryLatitude(), peer.deliveryLongitude())) {
                continue;
            }
            if (peer.orderStatus() == OrderStatus.READY
                    && !GeoDistance.isValidCoordinate(peer.restaurantLatitude(), peer.restaurantLongitude())) {
                continue;
            }
            unique.putIfAbsent(peer.orderId(), peer);
        }
        return List.copyOf(unique.values());
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
