package com.tomato.dispatch.service;

import com.tomato.common.geo.GeoDistance;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.order.entity.Order;
import com.tomato.rider.entity.Rider;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Pure compatibility evaluator enforcing at most 2 active orders per rider
 * (regardless of higher configured rider capacity) and proximity bounds between
 * restaurant pickups (<= 1.5 km default) and delivery drop-offs (<= 3.0 km default).
 */
@Component
public class OrderBatchCompatibilityEvaluator {

    public static final int HARD_MAX_BATCH_ORDERS = 2;

    private final DispatchProperties properties;

    public OrderBatchCompatibilityEvaluator(DispatchProperties properties) {
        this.properties = properties;
    }

    public BatchCompatibilityResult evaluate(
            Order candidateOrder,
            Rider candidateRider,
            List<Order> activeAssignedOrders,
            List<DispatchOffer> livePendingOffers
    ) {
        DispatchProperties.BatchingProperties batching = properties.batching();
        int configuredMax = batching.enabled()
                ? Math.min(batching.maxOrdersPerRider(), HARD_MAX_BATCH_ORDERS)
                : 1;
        int riderCap = candidateRider.getCapacity() != null ? candidateRider.getCapacity() : 0;
        int maxAllowed = Math.min(riderCap, configuredMax);

        Map<UUID, Order> otherAssigned = new LinkedHashMap<>();
        if (activeAssignedOrders != null) {
            for (Order existing : activeAssignedOrders) {
                if (existing != null && !existing.getId().equals(candidateOrder.getId())) {
                    otherAssigned.putIfAbsent(existing.getId(), existing);
                }
            }
        }

        Map<UUID, Order> otherPending = new LinkedHashMap<>();
        if (livePendingOffers != null) {
            for (DispatchOffer pending : livePendingOffers) {
                if (pending == null || pending.getOrder() == null) {
                    continue;
                }
                UUID orderId = pending.getOrder().getId();
                if (!orderId.equals(candidateOrder.getId()) && !otherAssigned.containsKey(orderId)) {
                    otherPending.putIfAbsent(orderId, pending.getOrder());
                }
            }
        }

        int committedAndPendingCount = otherAssigned.size() + otherPending.size();
        if (committedAndPendingCount >= maxAllowed) {
            return BatchCompatibilityResult.rejected("BATCH_CAP_REACHED");
        }
        if (committedAndPendingCount == 0) {
            return BatchCompatibilityResult.ok(false);
        }

        Double candRestLat = candidateOrder.getRestaurant() != null ? candidateOrder.getRestaurant().getLatitude() : null;
        Double candRestLng = candidateOrder.getRestaurant() != null ? candidateOrder.getRestaurant().getLongitude() : null;
        Double candDelivLat = candidateOrder.getDeliveryLatitude();
        Double candDelivLng = candidateOrder.getDeliveryLongitude();
        if (!GeoDistance.isValidCoordinate(candRestLat, candRestLng)
                || !GeoDistance.isValidCoordinate(candDelivLat, candDelivLng)) {
            return BatchCompatibilityResult.rejected("MISSING_CANDIDATE_COORDINATES");
        }

        double maxPickupKm = batching.maxPickupDistanceKm();
        double maxDeliveryKm = batching.maxDeliveryDistanceKm();

        for (Order existing : otherAssigned.values()) {
            BatchCompatibilityResult check = checkPair(
                    candRestLat, candRestLng, candDelivLat, candDelivLng,
                    existing, maxPickupKm, maxDeliveryKm, false
            );
            if (!check.compatible()) {
                return check;
            }
        }
        for (Order existingPending : otherPending.values()) {
            BatchCompatibilityResult check = checkPair(
                    candRestLat, candRestLng, candDelivLat, candDelivLng,
                    existingPending, maxPickupKm, maxDeliveryKm, true
            );
            if (!check.compatible()) {
                return check;
            }
        }

        return BatchCompatibilityResult.ok(true);
    }

    private BatchCompatibilityResult checkPair(
            double candRestLat,
            double candRestLng,
            double candDelivLat,
            double candDelivLng,
            Order existing,
            double maxPickupKm,
            double maxDeliveryKm,
            boolean isPendingOffer
    ) {
        Double exRestLat = existing.getRestaurant() != null ? existing.getRestaurant().getLatitude() : null;
        Double exRestLng = existing.getRestaurant() != null ? existing.getRestaurant().getLongitude() : null;
        Double exDelivLat = existing.getDeliveryLatitude();
        Double exDelivLng = existing.getDeliveryLongitude();
        if (!GeoDistance.isValidCoordinate(exRestLat, exRestLng)
                || !GeoDistance.isValidCoordinate(exDelivLat, exDelivLng)) {
            return BatchCompatibilityResult.rejected("MISSING_EXISTING_COORDINATES");
        }

        double pickupDistanceKm = GeoDistance.haversineKm(candRestLat, candRestLng, exRestLat, exRestLng);
        if (pickupDistanceKm > maxPickupKm) {
            return BatchCompatibilityResult.rejected(isPendingOffer ? "PENDING_OFFER_PICKUP_TOO_FAR" : "PICKUP_TOO_FAR");
        }

        double deliveryDistanceKm = GeoDistance.haversineKm(candDelivLat, candDelivLng, exDelivLat, exDelivLng);
        if (deliveryDistanceKm > maxDeliveryKm) {
            return BatchCompatibilityResult.rejected(isPendingOffer ? "PENDING_OFFER_DELIVERY_TOO_FAR" : "DELIVERY_TOO_FAR");
        }

        return BatchCompatibilityResult.ok(true);
    }

    public record BatchCompatibilityResult(boolean compatible, boolean isBatched, String reason) {
        static BatchCompatibilityResult ok(boolean isBatched) {
            return new BatchCompatibilityResult(true, isBatched, null);
        }

        static BatchCompatibilityResult rejected(String reason) {
            return new BatchCompatibilityResult(false, false, reason);
        }
    }
}
