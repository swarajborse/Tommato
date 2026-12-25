package com.tomato.tracking.service;

import com.tomato.order.enums.OrderStatus;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.metrics.TrackingMetrics;
import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * Computes explainable estimated arrival times (ETA) using the Haversine distance
 * formula, configurable travel speed, and order-stage-aware leg/buffer rules.
 */
@Service
public class EtaCalculationService implements TrackingEtaCalculator {

    private static final double EARTH_RADIUS_KM = 6371.0088;

    private final TrackingProperties trackingProperties;
    private final TrackingMetrics metrics;

    public EtaCalculationService(TrackingProperties trackingProperties, TrackingMetrics metrics) {
        this.trackingProperties = trackingProperties;
        this.metrics = metrics;
    }

    @Override
    public TrackingEtaDto calculateEta(TrackedOrderState orderState, RiderLocationSnapshot riderLocation, Instant now) {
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
                || !isValidCoordinate(riderLocation.latitude(), riderLocation.longitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Live rider location is unavailable or stale");
        }

        if (!isValidCoordinate(orderState.deliveryLatitude(), orderState.deliveryLongitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Delivery coordinates unavailable");
        }

        double effectiveSpeedKmh = Math.max(etaProps.averageSpeedKmh(), etaProps.minimumSpeedKmh());
        double riderLat = riderLocation.latitude();
        double riderLng = riderLocation.longitude();
        double delivLat = orderState.deliveryLatitude();
        double delivLng = orderState.deliveryLongitude();

        if (status == OrderStatus.PICKED_UP) {
            double distanceKm = round2(calculateDistanceKm(riderLat, riderLng, delivLat, delivLng));
            double travelMinutes = (distanceKm / effectiveSpeedKmh) * 60.0;
            int etaMinutes = distanceKm < 0.01 ? 0 : Math.max(1, (int) Math.ceil(travelMinutes));
            return TrackingEtaDto.available(etaMinutes, distanceKm, now);
        }

        if (!isValidCoordinate(orderState.restaurantLatitude(), orderState.restaurantLongitude())) {
            metrics.recordEtaFailure();
            return TrackingEtaDto.unavailable(now, "Restaurant coordinates unavailable");
        }

        double restLat = orderState.restaurantLatitude();
        double restLng = orderState.restaurantLongitude();
        double toRestaurantKm = calculateDistanceKm(riderLat, riderLng, restLat, restLng);
        double toDeliveryKm = calculateDistanceKm(restLat, restLng, delivLat, delivLng);
        double totalDistanceKm = round2(toRestaurantKm + toDeliveryKm);

        int pickupBuffer = Math.max(0, etaProps.pickupBufferMinutes());
        double travelMinutes = (totalDistanceKm / effectiveSpeedKmh) * 60.0 + pickupBuffer;
        int etaMinutes = (totalDistanceKm < 0.01 && pickupBuffer == 0)
                ? 0
                : Math.max(1, (int) Math.ceil(travelMinutes));

        return TrackingEtaDto.available(etaMinutes, totalDistanceKm, now);
    }

    public double calculateDistanceKm(double lat1, double lng1, double lat2, double lng2) {
        if (!isValidCoordinate(lat1, lng1) || !isValidCoordinate(lat2, lng2)) {
            throw new IllegalArgumentException("Coordinates must be valid latitude [-90,90] and longitude [-180,180]");
        }
        double latDistanceRad = Math.toRadians(lat2 - lat1);
        double lonDistanceRad = Math.toRadians(lng2 - lng1);
        double a = Math.sin(latDistanceRad / 2.0) * Math.sin(latDistanceRad / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(lonDistanceRad / 2.0) * Math.sin(lonDistanceRad / 2.0);
        double clampedA = Math.min(1.0, Math.max(0.0, a));
        double c = 2.0 * Math.atan2(Math.sqrt(clampedA), Math.sqrt(1.0 - clampedA));
        return EARTH_RADIUS_KM * c;
    }

    private boolean isValidCoordinate(Double lat, Double lng) {
        return lat != null
                && lng != null
                && Double.isFinite(lat)
                && Double.isFinite(lng)
                && lat >= -90.0
                && lat <= 90.0
                && lng >= -180.0
                && lng <= 180.0;
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
