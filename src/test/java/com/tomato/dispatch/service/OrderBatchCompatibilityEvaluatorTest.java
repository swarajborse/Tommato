package com.tomato.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.customer.entity.Customer;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.rider.entity.Rider;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OrderBatchCompatibilityEvaluatorTest {

    private final DispatchProperties defaultProps = new DispatchProperties(
            5.0, 30L, 10, 1000L, 2000L, 30L,
            new DispatchProperties.BatchingProperties(true, 2, 1.5, 3.0)
    );
    private final OrderBatchCompatibilityEvaluator evaluator = new OrderBatchCompatibilityEvaluator(defaultProps);

    @Test
    void allowsCompatibleBatchAndRejectsPickupOrDeliveryTooFar() {
        Rider rider = buildRider(4);
        // Existing: rest (19.8762, 75.3433) -> drop (19.8850, 75.3433)
        Order existing = buildOrder(19.8762, 75.3433, 19.8850, 75.3433);
        // Compatible: rest ~0.64 km north (<=1.5 km), drop ~1.1 km north (<=3.0 km)
        Order compatible = buildOrder(19.8820, 75.3433, 19.8950, 75.3433);
        // Pickup too far: rest ~2.2 km north (>1.5 km)
        Order pickupFar = buildOrder(19.8962, 75.3433, 19.8950, 75.3433);
        // Delivery too far: same rest, drop ~4.5 km north (>3.0 km)
        Order deliveryFar = buildOrder(19.8762, 75.3433, 19.9260, 75.3433);

        var ok = evaluator.evaluate(compatible, rider, List.of(existing), List.of());
        assertThat(ok.compatible()).isTrue();
        assertThat(ok.isBatched()).isTrue();

        var badPickup = evaluator.evaluate(pickupFar, rider, List.of(existing), List.of());
        assertThat(badPickup.compatible()).isFalse();
        assertThat(badPickup.reason()).isEqualTo("PICKUP_TOO_FAR");

        var badDelivery = evaluator.evaluate(deliveryFar, rider, List.of(existing), List.of());
        assertThat(badDelivery.compatible()).isFalse();
        assertThat(badDelivery.reason()).isEqualTo("DELIVERY_TOO_FAR");
    }

    @Test
    void enforcesHardMaxTwoActiveOrdersEvenWhenRiderCapacityIsHigher() {
        Rider highCapRider = buildRider(5);
        Order o1 = buildOrder(19.8762, 75.3433, 19.8800, 75.3433);
        Order o2 = buildOrder(19.8762, 75.3433, 19.8820, 75.3433);
        Order o3 = buildOrder(19.8762, 75.3433, 19.8830, 75.3433);

        var rejectedAssigned = evaluator.evaluate(o3, highCapRider, List.of(o1, o2), List.of());
        assertThat(rejectedAssigned.compatible()).isFalse();
        assertThat(rejectedAssigned.reason()).isEqualTo("BATCH_CAP_REACHED");

        // 1 assigned + 1 pending offer also fills the 2-order cap
        DispatchWorkflow wf = new DispatchWorkflow(o2, DispatchWorkflowStatus.OFFERING, 10, Instant.now());
        DispatchOffer pending = new DispatchOffer(
                wf, o2, highCapRider, DispatchOfferStatus.PENDING, 1,
                Instant.now(), Instant.now().plusSeconds(30)
        );
        var rejectedMixed = evaluator.evaluate(o3, highCapRider, List.of(o1), List.of(pending));
        assertThat(rejectedMixed.compatible()).isFalse();
        assertThat(rejectedMixed.reason()).isEqualTo("BATCH_CAP_REACHED");
    }

    @Test
    void rejectsIncompatiblePendingOfferAndFailsClosedOnMissingCoordinates() {
        Rider rider = buildRider(2);
        Order pendingOrder = buildOrder(19.8762, 75.3433, 19.8800, 75.3433);
        DispatchWorkflow wf = new DispatchWorkflow(pendingOrder, DispatchWorkflowStatus.OFFERING, 10, Instant.now());
        DispatchOffer pendingOffer = new DispatchOffer(
                wf, pendingOrder, rider, DispatchOfferStatus.PENDING, 1,
                Instant.now(), Instant.now().plusSeconds(30)
        );

        Order farOrder = buildOrder(19.8762, 75.3433, 19.9300, 75.3433);
        var incompatiblePending = evaluator.evaluate(farOrder, rider, List.of(), List.of(pendingOffer));
        assertThat(incompatiblePending.compatible()).isFalse();
        assertThat(incompatiblePending.reason()).isEqualTo("PENDING_OFFER_DELIVERY_TOO_FAR");

        Order missingRestCoords = buildOrder(null, 75.3433, 19.8810, 75.3433);
        var missing = evaluator.evaluate(missingRestCoords, rider, List.of(pendingOrder), List.of());
        assertThat(missing.compatible()).isFalse();
        assertThat(missing.reason()).isEqualTo("MISSING_CANDIDATE_COORDINATES");
    }

    private Rider buildRider(int capacity) {
        User u = new User("Rider", UUID.randomUUID() + "@test.com", "h", Role.RIDER, "9876543210");
        ReflectionTestUtils.setField(u, "id", UUID.randomUUID());
        Rider r = new Rider(u, capacity);
        ReflectionTestUtils.setField(r, "id", UUID.randomUUID());
        return r;
    }

    private Order buildOrder(Double restLat, Double restLng, Double delivLat, Double delivLng) {
        User cu = new User("C", UUID.randomUUID() + "@test.com", "h", Role.CUSTOMER, "9876543211");
        ReflectionTestUtils.setField(cu, "id", UUID.randomUUID());
        Customer customer = new Customer(cu);
        ReflectionTestUtils.setField(customer, "id", UUID.randomUUID());

        User ru = new User("R", UUID.randomUUID() + "@test.com", "h", Role.RESTAURANT, "9876543212");
        ReflectionTestUtils.setField(ru, "id", UUID.randomUUID());
        Restaurant restaurant = new Restaurant(ru, "Rest", "Addr", restLat, restLng);
        ReflectionTestUtils.setField(restaurant, "id", UUID.randomUUID());

        Order order = new Order(
                customer, restaurant, OrderStatus.READY, new BigDecimal("250.00"), "INR",
                "Dest", delivLat, delivLng, "k-" + UUID.randomUUID()
        );
        ReflectionTestUtils.setField(order, "id", UUID.randomUUID());
        return order;
    }
}
