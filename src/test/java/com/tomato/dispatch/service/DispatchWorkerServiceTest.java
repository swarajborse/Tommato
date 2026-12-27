package com.tomato.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.customer.entity.Customer;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchOutboxEventType;
import com.tomato.dispatch.enums.DispatchOutboxStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.metrics.DispatchMetrics;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.OrderPaymentEligibilityChecker;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class DispatchWorkerServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final DispatchOutboxEventRepository outboxRepository = mock(DispatchOutboxEventRepository.class);
    private final DispatchWorkflowRepository workflowRepository = mock(DispatchWorkflowRepository.class);
    private final DispatchOfferRepository offerRepository = mock(DispatchOfferRepository.class);
    private final DispatchHistoryRepository historyRepository = mock(DispatchHistoryRepository.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final RiderRepository riderRepository = mock(RiderRepository.class);
    private final OrderPaymentEligibilityChecker paymentChecker = mock(OrderPaymentEligibilityChecker.class);
    private final RiderLocationQueryService locationQueryService = mock(RiderLocationQueryService.class);
    private final DispatchProperties properties = new DispatchProperties(5.0, 30L, 10, 1000L, 2000L, 30L);
    private final OrderBatchCompatibilityEvaluator batchEvaluator = new OrderBatchCompatibilityEvaluator(properties);
    private final DispatchMetrics metrics = new DispatchMetrics(new SimpleMeterRegistry());
    private final SurgeAssignmentStrategy surgeStrategy =
            new SurgeAssignmentStrategy(orderRepository, locationQueryService, properties, metrics);

    private final DispatchWorkerService workerService = new DispatchWorkerService(
            outboxRepository,
            workflowRepository,
            offerRepository,
            historyRepository,
            orderRepository,
            riderRepository,
            paymentChecker,
            locationQueryService,
            batchEvaluator,
            surgeStrategy,
            properties,
            metrics,
            immediateTransactionTemplate(),
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
    );

    @Test
    void shouldSelectNearestNonExcludedEligibleRiderAndCreate30SecondPendingOffer() {
        Order order = buildOrder(UUID.randomUUID(), 19.8762, 75.3433, OrderStatus.READY);
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.PENDING, 10, FIXED_NOW.minusSeconds(5));
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());

        UUID rejectedRiderId = UUID.randomUUID();
        Rider nearestEligible = buildRider(UUID.randomUUID(), true, true, 2, 0);
        UUID secondRiderId = UUID.randomUUID();

        UUID outboxId = UUID.randomUUID();
        DispatchOutboxEvent outbox = new DispatchOutboxEvent(order, DispatchOutboxEventType.ORDER_READY, "ORDER_READY:" + order.getId(), FIXED_NOW);
        ReflectionTestUtils.setField(outbox, "id", outboxId);

        when(outboxRepository.claimByIdForUpdateSkipLocked(outboxId, FIXED_NOW)).thenReturn(Optional.of(outbox));
        when(outboxRepository.findById(outboxId)).thenReturn(Optional.of(outbox));
        when(orderRepository.findWithItemsById(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderId(order.getId())).thenReturn(Optional.of(workflow));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.existsByOrderIdAndStatusIn(any(), any())).thenReturn(false);
        when(offerRepository.findExcludedRiderIdsForOrderRound(order.getId(), workflow.getRoundStartedAt()))
                .thenReturn(List.of(rejectedRiderId));
        when(paymentChecker.checkAcceptanceEligibility(order.getId())).thenReturn(PaymentEligibilityStatus.PAID);

        when(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433, 5.0, 30)).thenReturn(List.of(
                candidate(rejectedRiderId, 0.2, 2, 0),
                candidate(nearestEligible.getId(), 0.8, 2, 0),
                candidate(secondRiderId, 1.5, 2, 0)
        ));
        when(riderRepository.findWithUserByIdForUpdate(nearestEligible.getId())).thenReturn(Optional.of(nearestEligible));
        when(offerRepository.saveAndFlush(any(DispatchOffer.class))).thenAnswer(inv -> {
            DispatchOffer saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
            return saved;
        });

        boolean created = workerService.processOutboxEvent(outboxId);

        assertThat(created).isTrue();
        ArgumentCaptor<DispatchOffer> offerCaptor = ArgumentCaptor.forClass(DispatchOffer.class);
        verify(offerRepository).saveAndFlush(offerCaptor.capture());
        DispatchOffer captured = offerCaptor.getValue();
        assertThat(captured.getRider().getId()).isEqualTo(nearestEligible.getId());
        assertThat(captured.getStatus()).isEqualTo(DispatchOfferStatus.PENDING);
        assertThat(captured.getAttemptNumber()).isEqualTo(1);
        assertThat(captured.getExpiresAt()).isEqualTo(FIXED_NOW.plusSeconds(30));

        assertThat(workflow.getStatus()).isEqualTo(DispatchWorkflowStatus.OFFERING);
        assertThat(outbox.getStatus()).isEqualTo(DispatchOutboxStatus.PROCESSED);
        verify(historyRepository).save(any(DispatchHistory.class));
    }

    @Test
    void shouldMarkWorkflowExhaustedWhenNoEligibleRidersOrRestaurantCoordsMissing() {
        Order missingCoordsOrder = buildOrder(UUID.randomUUID(), null, null, OrderStatus.READY);
        DispatchWorkflow wf = new DispatchWorkflow(missingCoordsOrder, DispatchWorkflowStatus.PENDING, 10, FIXED_NOW);
        ReflectionTestUtils.setField(wf, "id", UUID.randomUUID());

        when(orderRepository.findWithItemsById(missingCoordsOrder.getId())).thenReturn(Optional.of(missingCoordsOrder));
        when(orderRepository.findByIdForUpdate(missingCoordsOrder.getId())).thenReturn(Optional.of(missingCoordsOrder));
        when(workflowRepository.findByOrderId(missingCoordsOrder.getId())).thenReturn(Optional.of(wf));
        when(workflowRepository.findByOrderIdForUpdate(missingCoordsOrder.getId())).thenReturn(Optional.of(wf));
        when(paymentChecker.checkAcceptanceEligibility(missingCoordsOrder.getId())).thenReturn(PaymentEligibilityStatus.PAID);

        boolean result = workerService.executeDispatchForOrder(missingCoordsOrder.getId(), null);

        assertThat(result).isFalse();
        assertThat(wf.getStatus()).isEqualTo(DispatchWorkflowStatus.EXHAUSTED);
        verify(locationQueryService, never()).findNearbyAvailableRiders(anyDouble(), anyDouble(), anyDouble(), anyInt());
    }

    @Test
    void shouldMarkWorkflowExhaustedWithCooldownRetryWhenNearbySearchFindsNone() {
        Order order = buildOrder(UUID.randomUUID(), 19.8762, 75.3433, OrderStatus.READY);
        DispatchWorkflow wf = new DispatchWorkflow(order, DispatchWorkflowStatus.PENDING, 10, FIXED_NOW);
        ReflectionTestUtils.setField(wf, "id", UUID.randomUUID());

        when(orderRepository.findWithItemsById(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderId(order.getId())).thenReturn(Optional.of(wf));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(wf));
        when(paymentChecker.checkAcceptanceEligibility(order.getId())).thenReturn(PaymentEligibilityStatus.PAID);
        when(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433, 5.0, 30)).thenReturn(List.of());

        boolean result = workerService.executeDispatchForOrder(order.getId(), null);

        assertThat(result).isFalse();
        assertThat(wf.getStatus()).isEqualTo(DispatchWorkflowStatus.EXHAUSTED);
        assertThat(wf.getNextRetryAt()).isEqualTo(FIXED_NOW.plusSeconds(30));
    }

    private Order buildOrder(UUID orderId, Double restLat, Double restLng, OrderStatus status) {
        User cu = new User("C", "c@test.com", "h", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(cu, "id", UUID.randomUUID());
        Customer customer = new Customer(cu);
        ReflectionTestUtils.setField(customer, "id", UUID.randomUUID());

        User ru = new User("R", "r@test.com", "h", Role.RESTAURANT, "9876543211");
        ReflectionTestUtils.setField(ru, "id", UUID.randomUUID());
        Restaurant restaurant = new Restaurant(ru, "Spice", "Addr", restLat, restLng);
        ReflectionTestUtils.setField(restaurant, "id", UUID.randomUUID());

        Order order = new Order(customer, restaurant, status, new BigDecimal("500.00"), "INR", "Dest", 19.88, 75.35, "k1");
        ReflectionTestUtils.setField(order, "id", orderId);
        return order;
    }

    private Rider buildRider(UUID riderId, boolean active, boolean operationallyAvailable, int cap, int assigned) {
        User u = new User("Rider", riderId + "@test.com", "h", Role.RIDER, "9876543219");
        u.setActive(active);
        ReflectionTestUtils.setField(u, "id", UUID.randomUUID());
        Rider r = new Rider(u, cap);
        r.setActive(active);
        r.setOperationallyAvailable(operationallyAvailable);
        r.setAvailabilityStatus(RiderAvailabilityStatus.AVAILABLE);
        r.setAssignedOrderCount(assigned);
        ReflectionTestUtils.setField(r, "id", riderId);
        return r;
    }

    private NearbyRiderCandidate candidate(UUID riderId, double distKm, int cap, int assigned) {
        return new NearbyRiderCandidate(
                riderId, UUID.randomUUID(), "Rider", 19.876, 75.343, distKm, FIXED_NOW,
                cap, assigned, cap - assigned, RiderAvailabilityStatus.AVAILABLE
        );
    }

    private static TransactionTemplate immediateTransactionTemplate() {
        return new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
    }
}
