package com.tomato.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.customer.entity.Customer;
import com.tomato.dispatch.dto.OrderReadyOutboxSignal;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.metrics.DispatchMetrics;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.rider.entity.Rider;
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

class DispatchExpirationServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-24T12:00:35Z");

    private final DispatchOfferRepository offerRepository = mock(DispatchOfferRepository.class);
    private final DispatchWorkflowRepository workflowRepository = mock(DispatchWorkflowRepository.class);
    private final DispatchOutboxEventRepository outboxRepository = mock(DispatchOutboxEventRepository.class);
    private final DispatchHistoryRepository historyRepository = mock(DispatchHistoryRepository.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final DispatchMetrics metrics = new DispatchMetrics(new SimpleMeterRegistry());
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);

    private final DispatchExpirationService expirationService = new DispatchExpirationService(
            offerRepository,
            workflowRepository,
            outboxRepository,
            historyRepository,
            orderRepository,
            metrics,
            eventPublisher,
            immediateTransactionTemplate(),
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
    );

    @Test
    void shouldExpireTimedOutOfferAndEnqueueNextDispatchEvent() {
        Order order = buildReadyOrder();
        Rider rider = buildRider();
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, FIXED_NOW.minusSeconds(35));
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());
        DispatchOffer expiredOffer = new DispatchOffer(
                workflow, order, rider, DispatchOfferStatus.PENDING, 1,
                FIXED_NOW.minusSeconds(35), FIXED_NOW.minusSeconds(5)
        );
        ReflectionTestUtils.setField(expiredOffer, "id", UUID.randomUUID());

        when(offerRepository.findExpiredPendingOfferIds(FIXED_NOW)).thenReturn(List.of(expiredOffer.getId()));
        when(offerRepository.findWithAssociationsById(expiredOffer.getId())).thenReturn(Optional.of(expiredOffer));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.findByIdForUpdate(expiredOffer.getId())).thenReturn(Optional.of(expiredOffer));
        when(outboxRepository.findByDedupeKey("OFFER_EXPIRED:" + expiredOffer.getId())).thenReturn(Optional.empty());
        when(outboxRepository.saveAndFlush(any(DispatchOutboxEvent.class))).thenAnswer(inv -> {
            DispatchOutboxEvent ev = inv.getArgument(0);
            ReflectionTestUtils.setField(ev, "id", UUID.randomUUID());
            return ev;
        });

        int count = expirationService.expireDueOffers();

        assertThat(count).isEqualTo(1);
        assertThat(expiredOffer.getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
        assertThat(expiredOffer.getRespondedAt()).isEqualTo(FIXED_NOW);
        assertThat(workflow.getStatus()).isEqualTo(DispatchWorkflowStatus.PENDING);
        verify(historyRepository).save(any(DispatchHistory.class));
        verify(eventPublisher).publishEvent(any(OrderReadyOutboxSignal.class));
    }

    @Test
    void shouldBeNoOpWhenOfferAlreadyHandledOrNotYetExpired() {
        Order order = buildReadyOrder();
        Rider rider = buildRider();
        DispatchWorkflow workflow = new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, FIXED_NOW);
        ReflectionTestUtils.setField(workflow, "id", UUID.randomUUID());
        DispatchOffer futureOffer = new DispatchOffer(
                workflow, order, rider, DispatchOfferStatus.PENDING, 1,
                FIXED_NOW, FIXED_NOW.plusSeconds(30)
        );
        ReflectionTestUtils.setField(futureOffer, "id", UUID.randomUUID());

        when(offerRepository.findWithAssociationsById(futureOffer.getId())).thenReturn(Optional.of(futureOffer));
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(workflowRepository.findByOrderIdForUpdate(order.getId())).thenReturn(Optional.of(workflow));
        when(offerRepository.findByIdForUpdate(futureOffer.getId())).thenReturn(Optional.of(futureOffer));

        assertThat(expirationService.expireSingleOffer(futureOffer.getId())).isFalse();
        assertThat(futureOffer.getStatus()).isEqualTo(DispatchOfferStatus.PENDING);
        verify(outboxRepository, never()).saveAndFlush(any());
    }

    private Order buildReadyOrder() {
        User customerUser = new User("Cust", "cust@test.com", "hash", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(customerUser, "id", UUID.randomUUID());
        Customer customer = new Customer(customerUser);
        ReflectionTestUtils.setField(customer, "id", UUID.randomUUID());

        User restUser = new User("Rest", "rest@test.com", "hash", Role.RESTAURANT, "9876543211");
        ReflectionTestUtils.setField(restUser, "id", UUID.randomUUID());
        Restaurant restaurant = new Restaurant(restUser, "Cafe", "Main", 19.8762, 75.3433);
        ReflectionTestUtils.setField(restaurant, "id", UUID.randomUUID());

        Order order = new Order(customer, restaurant, OrderStatus.READY, new BigDecimal("500.00"), "INR", "Addr", 19.88, 75.35, "k");
        ReflectionTestUtils.setField(order, "id", UUID.randomUUID());
        return order;
    }

    private Rider buildRider() {
        User user = new User("Rider", "r@test.com", "hash", Role.RIDER, "9876543212");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        Rider rider = new Rider(user, 2);
        ReflectionTestUtils.setField(rider, "id", UUID.randomUUID());
        return rider;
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
