package com.tomato.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.BadRequestException;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.exception.IdempotencyConflictException;
import com.tomato.order.mapper.OrderMapper;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class OrderServiceIdempotencyUnitTest {

    @Mock
    private OrderCreationTxService creationTxService;
    @Mock
    private OrderRepository orderRepository;
    @Mock
    private OrderStatusHistoryRepository historyRepository;
    @Mock
    private CustomerRepository customerRepository;
    @Mock
    private RestaurantRepository restaurantRepository;
    @Mock
    private RiderRepository riderRepository;

    private OrderService orderService;
    private UserPrincipal customerPrincipal;
    private CreateOrderRequest sampleRequest;

    @BeforeEach
    void setUp() {
        orderService = new OrderService(
                new OrderPricingService(),
                new OrderRequestHashService(),
                creationTxService,
                orderRepository,
                historyRepository,
                customerRepository,
                restaurantRepository,
                riderRepository,
                new OrderMapper()
        );

        User custUser = new User("Cust", "cust@test.com", "hash", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(custUser, "id", UUID.randomUUID());
        customerPrincipal = UserPrincipal.from(custUser);

        sampleRequest = new CreateOrderRequest(
                UUID.randomUUID(),
                List.of(new CreateOrderItemRequest("Pizza", 2, new BigDecimal("250.00"))),
                "123 Sample Address",
                19.8762,
                75.3433,
                "INR"
        );
    }

    @Test
    void shouldRejectMissingOrBlankIdempotencyKey() {
        assertThatThrownBy(() -> orderService.createOrder(null, sampleRequest, customerPrincipal))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> orderService.createOrder("   ", sampleRequest, customerPrincipal))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(creationTxService);
    }

    @Test
    void shouldResolveConcurrentUniqueConstraintViolationGracefully() {
        UUID customerId = UUID.randomUUID();
        OrderResponse committedResponse = new OrderResponse(
                UUID.randomUUID(), OrderStatus.PLACED, new BigDecimal("500.00"), customerId,
                sampleRequest.restaurantId(), "INR", "123 Sample Address", 19.8762, 75.3433,
                List.of(), Instant.now(), Instant.now()
        );
        OrderService.OrderCreationResult replay =
                new OrderService.OrderCreationResult(committedResponse, HttpStatus.CREATED);

        when(creationTxService.resolveCustomerIdByUserId(customerPrincipal.getId())).thenReturn(customerId);
        when(creationTxService.findExistingIdempotentResult(any(), any(), any()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(replay));
        when(creationTxService.createOrderAtomically(any(), any(), any(), any(), any(), any()))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        OrderService.OrderCreationResult result = orderService.createOrder("key-race", sampleRequest, customerPrincipal);

        assertThat(result.order().id()).isEqualTo(committedResponse.id());
        assertThat(result.httpStatus()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void shouldPropagateIdempotencyConflictWhenDifferentPayloadWinsRace() {
        UUID customerId = UUID.randomUUID();
        when(creationTxService.resolveCustomerIdByUserId(customerPrincipal.getId())).thenReturn(customerId);
        when(creationTxService.findExistingIdempotentResult(any(), any(), any()))
                .thenReturn(Optional.empty())
                .thenThrow(new IdempotencyConflictException("conflict"));
        when(creationTxService.createOrderAtomically(any(), any(), any(), any(), any(), any()))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> orderService.createOrder("key-conflict", sampleRequest, customerPrincipal))
                .isInstanceOf(IdempotencyConflictException.class);
        verify(creationTxService).createOrderAtomically(any(), any(), any(), any(), any(), any());
    }
}
