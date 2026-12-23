package com.tomato.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.exception.InvalidOrderStateTransitionException;
import com.tomato.order.repository.OrderRepository;
import com.tomato.payment.dto.InitiatePaymentRequest;
import com.tomato.payment.dto.PaymentInitiationResult;
import com.tomato.payment.dto.PaymentResponse;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.exception.PaymentProcessingConflictException;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class PaymentServiceUnitTest {

    private final PaymentRepository paymentRepository = mock(PaymentRepository.class);
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final CustomerRepository customerRepository = mock(CustomerRepository.class);
    private final RestaurantRepository restaurantRepository = mock(RestaurantRepository.class);
    private final PaymentProvider paymentProvider = mock(PaymentProvider.class);
    private final PaymentService paymentService = new PaymentService(
            paymentRepository,
            orderRepository,
            customerRepository,
            restaurantRepository,
            paymentProvider,
            new PaymentMapper()
    );

    @Test
    void shouldCreatePendingPaymentUsingServerOrderTotal() {
        Customer owner = buildCustomer(UUID.randomUUID(), UUID.randomUUID());
        Restaurant restaurant = buildRestaurant(UUID.randomUUID(), UUID.randomUUID());
        UUID orderId = UUID.randomUUID();
        Order order = buildOrder(orderId, owner, restaurant, OrderStatus.PLACED, new BigDecimal("600.00"));
        UserPrincipal principal = UserPrincipal.from(owner.getUser());

        when(customerRepository.findByUserId(principal.getId())).thenReturn(Optional.of(owner));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderIdForUpdate(orderId)).thenReturn(List.of());
        when(paymentProvider.initiatePayment(order))
                .thenReturn(new PaymentInitiationResult("MOCK_GATEWAY", "mock_pay_123"));
        when(paymentRepository.saveAndFlush(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            ReflectionTestUtils.setField(p, "id", UUID.randomUUID());
            return p;
        });

        PaymentService.PaymentInitiationOutcome outcome =
                paymentService.initiatePayment(new InitiatePaymentRequest(orderId), principal);

        assertThat(outcome.httpStatus()).isEqualTo(HttpStatus.CREATED);
        assertThat(outcome.payment().amount()).isEqualByComparingTo(new BigDecimal("600.00"));
        assertThat(outcome.payment().currency()).isEqualTo("INR");
        assertThat(outcome.payment().status()).isEqualTo(PaymentStatus.PENDING);

        ArgumentCaptor<Payment> savedCaptor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).saveAndFlush(savedCaptor.capture());
        assertThat(savedCaptor.getValue().getAmount()).isEqualByComparingTo("600.00");
    }

    @Test
    void shouldReuseExistingPendingPaymentWithoutInvokingProviderTwice() {
        Customer owner = buildCustomer(UUID.randomUUID(), UUID.randomUUID());
        Restaurant restaurant = buildRestaurant(UUID.randomUUID(), UUID.randomUUID());
        UUID orderId = UUID.randomUUID();
        Order order = buildOrder(orderId, owner, restaurant, OrderStatus.PLACED, new BigDecimal("350.00"));
        Payment existingPending = new Payment(
                order, "MOCK_GATEWAY", "mock_existing", new BigDecimal("350.00"), "INR", PaymentStatus.PENDING
        );
        ReflectionTestUtils.setField(existingPending, "id", UUID.randomUUID());
        UserPrincipal principal = UserPrincipal.from(owner.getUser());

        when(customerRepository.findByUserId(principal.getId())).thenReturn(Optional.of(owner));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(paymentRepository.findByOrderIdForUpdate(orderId)).thenReturn(List.of(existingPending));

        PaymentService.PaymentInitiationOutcome outcome =
                paymentService.initiatePayment(new InitiatePaymentRequest(orderId), principal);

        assertThat(outcome.httpStatus()).isEqualTo(HttpStatus.OK);
        assertThat(outcome.payment().id()).isEqualTo(existingPending.getId());
        verify(paymentProvider, never()).initiatePayment(any());
        verify(paymentRepository, never()).saveAndFlush(any());
    }

    @Test
    void shouldRejectNonOwnerAlreadyPaidOrNonPlacedOrderInitiation() {
        Customer owner = buildCustomer(UUID.randomUUID(), UUID.randomUUID());
        Customer otherCustomer = buildCustomer(UUID.randomUUID(), UUID.randomUUID());
        Restaurant restaurant = buildRestaurant(UUID.randomUUID(), UUID.randomUUID());
        UUID orderId = UUID.randomUUID();
        Order placedOrder = buildOrder(orderId, owner, restaurant, OrderStatus.PLACED, new BigDecimal("200.00"));

        UserPrincipal otherPrincipal = UserPrincipal.from(otherCustomer.getUser());
        when(customerRepository.findByUserId(otherPrincipal.getId())).thenReturn(Optional.of(otherCustomer));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(placedOrder));
        assertThatThrownBy(() -> paymentService.initiatePayment(new InitiatePaymentRequest(orderId), otherPrincipal))
                .isInstanceOf(ResourceNotFoundException.class);

        Order acceptedOrder = buildOrder(orderId, owner, restaurant, OrderStatus.ACCEPTED, new BigDecimal("200.00"));
        UserPrincipal ownerPrincipal = UserPrincipal.from(owner.getUser());
        when(customerRepository.findByUserId(ownerPrincipal.getId())).thenReturn(Optional.of(owner));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(acceptedOrder));
        assertThatThrownBy(() -> paymentService.initiatePayment(new InitiatePaymentRequest(orderId), ownerPrincipal))
                .isInstanceOf(InvalidOrderStateTransitionException.class);

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(placedOrder));
        Payment succeeded = new Payment(
                placedOrder, "MOCK_GATEWAY", "mock_ok", new BigDecimal("200.00"), "INR", PaymentStatus.SUCCEEDED
        );
        when(paymentRepository.findByOrderIdForUpdate(orderId)).thenReturn(List.of(succeeded));
        assertThatThrownBy(() -> paymentService.initiatePayment(new InitiatePaymentRequest(orderId), ownerPrincipal))
                .isInstanceOf(PaymentProcessingConflictException.class);
    }

    @Test
    void shouldEnforceOrderReadOwnershipWhenLookingUpPayment() {
        Customer owner = buildCustomer(UUID.randomUUID(), UUID.randomUUID());
        Customer other = buildCustomer(UUID.randomUUID(), UUID.randomUUID());
        Restaurant restaurant = buildRestaurant(UUID.randomUUID(), UUID.randomUUID());
        UUID orderId = UUID.randomUUID();
        Order order = buildOrder(orderId, owner, restaurant, OrderStatus.PLACED, new BigDecimal("500.00"));
        Payment payment = new Payment(
                order, "MOCK_GATEWAY", "mock_1", new BigDecimal("500.00"), "INR", PaymentStatus.PENDING
        );
        ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId)).thenReturn(Optional.of(payment));
        when(restaurantRepository.findByUserId(restaurant.getUser().getId())).thenReturn(Optional.of(restaurant));

        PaymentResponse restaurantView = paymentService.getLatestPaymentForOrder(
                orderId, UserPrincipal.from(restaurant.getUser())
        );
        assertThat(restaurantView.orderId()).isEqualTo(orderId);

        UserPrincipal otherCustomerPrincipal = UserPrincipal.from(other.getUser());
        when(customerRepository.findByUserId(otherCustomerPrincipal.getId())).thenReturn(Optional.of(other));
        assertThatThrownBy(() -> paymentService.getLatestPaymentForOrder(orderId, otherCustomerPrincipal))
                .isInstanceOf(ResourceNotFoundException.class);

        User riderUser = new User("Rider", "r@example.com", "hash", Role.RIDER, "9876543210");
        ReflectionTestUtils.setField(riderUser, "id", UUID.randomUUID());
        assertThatThrownBy(() -> paymentService.getLatestPaymentForOrder(orderId, UserPrincipal.from(riderUser)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    private Customer buildCustomer(UUID customerId, UUID userId) {
        User user = new User("Cust", userId + "@example.com", "hash", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(user, "id", userId);
        Customer customer = new Customer(user);
        ReflectionTestUtils.setField(customer, "id", customerId);
        return customer;
    }

    private Restaurant buildRestaurant(UUID restaurantId, UUID userId) {
        User user = new User("Rest", userId + "@example.com", "hash", Role.RESTAURANT, "9876543210");
        ReflectionTestUtils.setField(user, "id", userId);
        Restaurant restaurant = new Restaurant(user, "Rest", "Addr", 19.0, 75.0);
        ReflectionTestUtils.setField(restaurant, "id", restaurantId);
        return restaurant;
    }

    private Order buildOrder(UUID orderId, Customer customer, Restaurant restaurant, OrderStatus status, BigDecimal total) {
        Order order = new Order(
                customer, restaurant, status, total, "INR", "Addr", 19.8, 75.3, "idem-1"
        );
        ReflectionTestUtils.setField(order, "id", orderId);
        return order;
    }
}
