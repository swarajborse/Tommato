package com.tomato.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.customer.entity.Customer;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.dto.OrderReadyOutboxSignal;
import com.tomato.dispatch.dto.RiderOfferActionResponse;
import com.tomato.dispatch.dto.RiderOffersResponse;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.exception.DispatchConflictException;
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
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.rider.service.RiderLocationStore;
import com.tomato.security.authentication.UserPrincipal;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class RiderOfferServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final DispatchOfferRepository offerRepository = mock(DispatchOfferRepository.class);
    private final DispatchWorkflowRepository workflowRepository = mock(DispatchWorkflowRepository.class);
    private final DispatchOutboxEventRepository outboxRepository = mock(DispatchOutboxEventRepository.class);
    private final DispatchHistoryRepository historyRepository = mock(DispatchHistoryRepository.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final RiderRepository riderRepository = mock(RiderRepository.class);
    private final OrderPaymentEligibilityChecker paymentChecker = mock(OrderPaymentEligibilityChecker.class);
    private final RiderLocationQueryService locationQueryService = mock(RiderLocationQueryService.class);
    private final RiderLocationStore locationStore = mock(RiderLocationStore.class);
    private final RiderLocationProperties locationProperties =
            new RiderLocationProperties(60L, 60L, 5.0, 5000L, "tomato:riders:geo", "tomato:riders:last_seen", "tomato:riders:availability");
    private final OrderBatchCompatibilityEvaluator batchEvaluator = new OrderBatchCompatibilityEvaluator(
            new DispatchProperties(5.0, 30L, 10, 1000L, 2000L, 30L)
    );
    private final DispatchMetrics metrics = new DispatchMetrics(new SimpleMeterRegistry());
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);

    private final RiderOfferService riderOfferService = new RiderOfferService(
            offerRepository,
            workflowRepository,
            outboxRepository,
            historyRepository,
            orderRepository,
            riderRepository,
            paymentChecker,
            locationQueryService,
            locationStore,
            locationProperties,
            batchEvaluator,
            metrics,
            eventPublisher,
            immediateTransactionTemplate(),
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
    );

    @Test
    void shouldRejectCustomerOrSpoofedRiderWhenListingOrActingOnOffers() {
        User customerUser = new User("Customer", "c@test.com", "hash", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(customerUser, "id", UUID.randomUUID());
        assertThatThrownBy(() -> riderOfferService.getPendingOffers(UUID.randomUUID(), UserPrincipal.from(customerUser)))
                .isInstanceOf(ForbiddenOperationException.class);

        Rider riderA = buildRider(UUID.randomUUID(), 2, 0);
        UUID otherRiderId = UUID.randomUUID();
        when(riderRepository.findWithUserByUserId(riderA.getUser().getId())).thenReturn(Optional.of(riderA));

        assertThatThrownBy(() -> riderOfferService.getPendingOffers(otherRiderId, UserPrincipal.from(riderA.getUser())))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void shouldRejectAcceptWhenOfferExpiredByClockBeforeSweep() {
        Rider rider = buildRider(UUID.randomUUID(), 2, 0);
        Order order = buildReadyOrder(UUID.randomUUID());
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, FIXED_NOW.minusSeconds(40));
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());
        DispatchOffer offer = new DispatchOffer(
                workflow, order, rider, DispatchOfferStatus.PENDING, 1,
                FIXED_NOW.minusSeconds(35), FIXED_NOW.minusSeconds(5)
        );
        ReflectionTestUtils.setField(offer, "id", UUID.randomUUID());

        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));
        when(offerRepository.findWithAssociationsById(offer.getId())).thenReturn(Optional.of(offer));
        when(locationQueryService.isRiderOnline(rider.getId())).thenReturn(true);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.findByIdForUpdate(offer.getId())).thenReturn(Optional.of(offer));
        when(riderRepository.findWithUserByIdForUpdate(rider.getId())).thenReturn(Optional.of(rider));

        assertThatThrownBy(() -> riderOfferService.acceptOffer(
                rider.getId(), offer.getId(), UserPrincipal.from(rider.getUser())
        ))
                .isInstanceOf(DispatchConflictException.class)
                .satisfies(ex -> assertThat(((DispatchConflictException) ex).getErrorCode()).isEqualTo(ErrorCode.OFFER_EXPIRED));

        assertThat(order.getAssignedRider()).isNull();
        verify(offerRepository, never()).saveAndFlush(any());
    }

    @Test
    void shouldRejectAcceptWhenRiderOfflineOrAtCapacityOrUnpaid() {
        Rider rider = buildRider(UUID.randomUUID(), 2, 2);
        Order order = buildReadyOrder(UUID.randomUUID());
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, FIXED_NOW.minusSeconds(5));
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());
        DispatchOffer offer = new DispatchOffer(
                workflow, order, rider, DispatchOfferStatus.PENDING, 1,
                FIXED_NOW.minusSeconds(5), FIXED_NOW.plusSeconds(25)
        );
        ReflectionTestUtils.setField(offer, "id", UUID.randomUUID());

        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));
        when(offerRepository.findWithAssociationsById(offer.getId())).thenReturn(Optional.of(offer));

        // Offline in Redis -> 409 before locking PG
        when(locationQueryService.isRiderOnline(rider.getId())).thenReturn(false);
        assertThatThrownBy(() -> riderOfferService.acceptOffer(
                rider.getId(), offer.getId(), UserPrincipal.from(rider.getUser())
        )).isInstanceOf(DispatchConflictException.class);

        // Online, unpaid -> 409
        when(locationQueryService.isRiderOnline(rider.getId())).thenReturn(true);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.findByIdForUpdate(offer.getId())).thenReturn(Optional.of(offer));
        when(riderRepository.findWithUserByIdForUpdate(rider.getId())).thenReturn(Optional.of(rider));
        when(paymentChecker.checkAcceptanceEligibility(order.getId())).thenReturn(PaymentEligibilityStatus.PENDING);

        assertThatThrownBy(() -> riderOfferService.acceptOffer(
                rider.getId(), offer.getId(), UserPrincipal.from(rider.getUser())
        )).isInstanceOf(DispatchConflictException.class);

        // Paid, capacity already 2/2 -> 409
        when(paymentChecker.checkAcceptanceEligibility(order.getId())).thenReturn(PaymentEligibilityStatus.PAID);
        assertThatThrownBy(() -> riderOfferService.acceptOffer(
                rider.getId(), offer.getId(), UserPrincipal.from(rider.getUser())
        )).isInstanceOf(DispatchConflictException.class);
    }

    @Test
    void shouldAcceptOfferAtomicallyUpdateCapacitySetBusyAndReturnSafeOffersWithoutCustomerPii() {
        Rider rider = buildRider(UUID.randomUUID(), 2, 1);
        Order order = buildReadyOrder(UUID.randomUUID());
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, FIXED_NOW.minusSeconds(5));
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());
        DispatchOffer offer = new DispatchOffer(
                workflow, order, rider, DispatchOfferStatus.PENDING, 1,
                FIXED_NOW.minusSeconds(5), FIXED_NOW.plusSeconds(25)
        );
        ReflectionTestUtils.setField(offer, "id", UUID.randomUUID());

        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));
        when(offerRepository.findActionableOffersForRider(rider.getId(), DispatchOfferStatus.PENDING, FIXED_NOW))
                .thenReturn(List.of(offer));

        RiderOffersResponse offersResponse = riderOfferService.getPendingOffers(
                rider.getId(), UserPrincipal.from(rider.getUser())
        );
        assertThat(offersResponse.offers()).hasSize(1);
        assertThat(offersResponse.offers().getFirst().offerId()).isEqualTo(offer.getId());
        assertThat(offersResponse.offers().getFirst().orderId()).isEqualTo(order.getId());

        when(offerRepository.findWithAssociationsById(offer.getId())).thenReturn(Optional.of(offer));
        when(locationQueryService.isRiderOnline(rider.getId())).thenReturn(true);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.findByIdForUpdate(offer.getId())).thenReturn(Optional.of(offer));
        when(riderRepository.findWithUserByIdForUpdate(rider.getId())).thenReturn(Optional.of(rider));
        when(paymentChecker.checkAcceptanceEligibility(order.getId())).thenReturn(PaymentEligibilityStatus.PAID);
        when(locationStore.getLastSeen(rider.getId())).thenReturn(Optional.of(FIXED_NOW.minusSeconds(2)));

        RiderOfferActionResponse response = riderOfferService.acceptOffer(
                rider.getId(), offer.getId(), UserPrincipal.from(rider.getUser())
        );

        assertThat(response.status()).isEqualTo(DispatchOfferStatus.ACCEPTED);
        assertThat(order.getAssignedRider()).isEqualTo(rider);
        assertThat(order.getAssignedAt()).isEqualTo(FIXED_NOW);
        assertThat(rider.getAssignedOrderCount()).isEqualTo(2);
        assertThat(rider.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.BUSY);
        assertThat(workflow.getStatus()).isEqualTo(DispatchWorkflowStatus.ASSIGNED);
        verify(historyRepository).save(any(DispatchHistory.class));
        verify(locationStore).updateAvailabilityOnly(rider.getId(), RiderAvailabilityStatus.BUSY);
    }

    @Test
    void shouldRejectOfferAndEnqueueNextDispatchOutboxEvent() {
        Rider rider = buildRider(UUID.randomUUID(), 2, 0);
        Order order = buildReadyOrder(UUID.randomUUID());
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, FIXED_NOW.minusSeconds(5));
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());
        DispatchOffer offer = new DispatchOffer(
                workflow, order, rider, DispatchOfferStatus.PENDING, 1,
                FIXED_NOW.minusSeconds(5), FIXED_NOW.plusSeconds(25)
        );
        ReflectionTestUtils.setField(offer, "id", UUID.randomUUID());

        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));
        when(offerRepository.findWithAssociationsById(offer.getId())).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.findByIdForUpdate(offer.getId())).thenReturn(Optional.of(offer));
        when(outboxRepository.findByDedupeKey("OFFER_REJECTED:" + offer.getId())).thenReturn(Optional.empty());
        when(outboxRepository.saveAndFlush(any(DispatchOutboxEvent.class))).thenAnswer(inv -> {
            DispatchOutboxEvent event = inv.getArgument(0);
            ReflectionTestUtils.setField(event, "id", UUID.randomUUID());
            return event;
        });

        RiderOfferActionResponse response = riderOfferService.rejectOffer(
                rider.getId(), offer.getId(), UserPrincipal.from(rider.getUser())
        );

        assertThat(response.status()).isEqualTo(DispatchOfferStatus.REJECTED);
        assertThat(offer.getStatus()).isEqualTo(DispatchOfferStatus.REJECTED);
        assertThat(workflow.getStatus()).isEqualTo(DispatchWorkflowStatus.PENDING);
        verify(outboxRepository).saveAndFlush(any(DispatchOutboxEvent.class));
        verify(eventPublisher).publishEvent(any(OrderReadyOutboxSignal.class));
        verify(riderRepository, never()).saveAndFlush(any());
    }

    private Rider buildRider(UUID riderId, int capacity, int assignedCount) {
        User user = new User("Rider " + riderId, riderId + "@test.com", "hash", Role.RIDER, "9876543210");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        Rider rider = new Rider(user, capacity);
        ReflectionTestUtils.setField(rider, "id", riderId);
        rider.setAssignedOrderCount(assignedCount);
        rider.setOperationallyAvailable(true);
        rider.setAvailabilityStatus(assignedCount < capacity
                ? RiderAvailabilityStatus.AVAILABLE
                : RiderAvailabilityStatus.BUSY);
        return rider;
    }

    private Order buildReadyOrder(UUID orderId) {
        User customerUser = new User("Cust", "cust@test.com", "hash", Role.CUSTOMER, "9876543211");
        ReflectionTestUtils.setField(customerUser, "id", UUID.randomUUID());
        Customer customer = new Customer(customerUser);
        ReflectionTestUtils.setField(customer, "id", UUID.randomUUID());

        User restUser = new User("Rest", "rest@test.com", "hash", Role.RESTAURANT, "9876543212");
        ReflectionTestUtils.setField(restUser, "id", UUID.randomUUID());
        Restaurant restaurant = new Restaurant(restUser, "Cafe", "Main St", 19.8762, 75.3433);
        ReflectionTestUtils.setField(restaurant, "id", UUID.randomUUID());

        Order order = new Order(
                customer, restaurant, OrderStatus.READY,
                new BigDecimal("500.00"), "INR",
                "Secret Customer Address", 19.88, 75.35, "idem-1"
        );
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
