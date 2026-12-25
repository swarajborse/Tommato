package com.tomato.tracking.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.common.event.OrderStatusChangedEvent;
import com.tomato.common.event.RiderLocationUpdatedEvent;
import com.tomato.customer.entity.Customer;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.metrics.TrackingMetrics;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class InMemoryTrackingEventPublisherTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-25T12:00:00Z");

    private final TrackingRouter trackingRouter = mock(TrackingRouter.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final RiderLocationQueryService locationQueryService = mock(RiderLocationQueryService.class);
    private final TrackingMetrics metrics = new TrackingMetrics(new SimpleMeterRegistry());
    private final EtaCalculationService etaService = new EtaCalculationService(TrackingProperties.defaults(), metrics);
    private final InMemoryTrackingEventPublisher publisher = new InMemoryTrackingEventPublisher(
            trackingRouter,
            orderRepository,
            locationQueryService,
            etaService,
            metrics,
            immediateTransactionTemplate(),
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
    );

    @Test
    void shouldDeduplicateRepeatedStatusAndEmitTerminalEventOnDelivered() {
        UUID orderId = UUID.randomUUID();
        when(trackingRouter.hasSubscribersForOrder(orderId)).thenReturn(true);
        when(trackingRouter.nextSequence(eq(orderId), anyLong())).thenReturn(1L, 2L, 3L);

        OrderStatusChangedEvent accepted = new OrderStatusChangedEvent(
                orderId, OrderStatus.PLACED, OrderStatus.ACCEPTED, null,
                19.87, 75.34, 19.90, 75.35, "Accepted", FIXED_NOW
        );
        publisher.publishOrderStatusChanged(accepted);
        publisher.publishOrderStatusChanged(accepted); // Duplicate suppressed cleanly

        verify(trackingRouter, times(1)).broadcastToOrder(
                eq(orderId), eq("order_status"), any(), eq(1L), any()
        );

        OrderStatusChangedEvent delivered = new OrderStatusChangedEvent(
                orderId, OrderStatus.PICKED_UP, OrderStatus.DELIVERED, UUID.randomUUID(),
                19.87, 75.34, 19.90, 75.35, "Done", FIXED_NOW.plusSeconds(10)
        );
        publisher.publishOrderStatusChanged(delivered);

        verify(trackingRouter, times(1)).broadcastToOrderWithTerminalCompletion(
                eq(orderId), eq("order_status"), any(), anyLong(), any(),
                eq("order_delivered"), any(), anyLong(), any()
        );
    }

    @Test
    void shouldRouteRiderLocationOnlyToTrackedOrdersAssignedToThatRider() {
        UUID riderId = UUID.randomUUID();
        Order orderA = buildOrder(UUID.randomUUID(), OrderStatus.PICKED_UP, 19.90, 75.35);
        Order orderB = buildOrder(UUID.randomUUID(), OrderStatus.READY, 19.91, 75.36);

        when(trackingRouter.hasAnySubscribers()).thenReturn(true);
        when(orderRepository.findByAssignedRiderIdAndStatusIn(eq(riderId), any())).thenReturn(List.of(orderA, orderB));
        when(trackingRouter.hasSubscribersForOrder(orderA.getId())).thenReturn(true);
        when(trackingRouter.hasSubscribersForOrder(orderB.getId())).thenReturn(false);
        when(trackingRouter.nextSequence(eq(orderA.getId()), anyLong())).thenReturn(1L, 2L);

        publisher.publishRiderLocationUpdate(new RiderLocationUpdatedEvent(riderId, 19.88, 75.34, FIXED_NOW));

        verify(trackingRouter, times(1)).broadcastToOrder(
                eq(orderA.getId()), eq("rider_location"), any(), eq(1L), any()
        );
        verify(trackingRouter, times(1)).broadcastToOrder(
                eq(orderA.getId()), eq("eta_update"), any(), eq(2L), any()
        );
        verify(trackingRouter, never()).broadcastToOrder(
                eq(orderB.getId()), any(), any(), anyLong(), any()
        );
    }

    private Order buildOrder(UUID orderId, OrderStatus status, double delivLat, double delivLng) {
        User cu = new User("Cust", "c@test.com", "h", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(cu, "id", UUID.randomUUID());
        Customer customer = new Customer(cu);
        User ru = new User("Rest", "r@test.com", "h", Role.RESTAURANT, "9876543211");
        ReflectionTestUtils.setField(ru, "id", UUID.randomUUID());
        Restaurant restaurant = new Restaurant(ru, "R", "A", 19.8762, 75.3433);

        Order order = new Order(customer, restaurant, status, new BigDecimal("250.00"), "INR", "Addr", delivLat, delivLng, "k-" + orderId);
        ReflectionTestUtils.setField(order, "id", orderId);
        return order;
    }

    private TransactionTemplate immediateTransactionTemplate() {
        return new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
    }
}
