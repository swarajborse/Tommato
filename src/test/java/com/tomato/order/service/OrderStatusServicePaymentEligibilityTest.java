package com.tomato.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.dto.UpdateOrderStatusRequest;
import com.tomato.order.entity.Order;
import com.tomato.order.entity.OrderStatusHistory;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.exception.OrderAcceptanceNotAllowedException;
import com.tomato.order.mapper.OrderMapper;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class OrderStatusServicePaymentEligibilityTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Mock
    private CustomerRepository customerRepository;
    @Mock
    private RestaurantRepository restaurantRepository;
    @Mock
    private RiderRepository riderRepository;
    @Mock
    private OrderPaymentEligibilityChecker paymentEligibilityChecker;
    @Mock
    private OrderDispatchHook orderDispatchHook;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private OrderStatusService orderStatusService;

    private UUID orderId;
    private UUID restaurantUserId;
    private Order placedOrder;
    private Restaurant restaurant;
    private UserPrincipal restaurantPrincipal;
    private UserPrincipal adminPrincipal;

    @BeforeEach
    void setUp() {
        orderStatusService = new OrderStatusService(
                orderRepository,
                orderStatusHistoryRepository,
                customerRepository,
                restaurantRepository,
                riderRepository,
                new OrderStateMachine(),
                paymentEligibilityChecker,
                OrderPolicyProperties.defaults(),
                orderDispatchHook,
                new OrderMapper(),
                eventPublisher
        );

        User custUser = new User("Customer", "cust@test.com", "hash", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(custUser, "id", UUID.randomUUID());
        Customer customer = new Customer(custUser);
        ReflectionTestUtils.setField(customer, "id", UUID.randomUUID());

        restaurantUserId = UUID.randomUUID();
        User restUser = new User("Rest Owner", "rest@test.com", "hash", Role.RESTAURANT, "9876543211");
        ReflectionTestUtils.setField(restUser, "id", restaurantUserId);
        restaurant = new Restaurant(restUser, "Spice Hub", "MG Road", 18.52, 73.85);
        ReflectionTestUtils.setField(restaurant, "id", UUID.randomUUID());

        User adminUser = new User("Admin", "admin@test.com", "hash", Role.ADMIN, null);
        ReflectionTestUtils.setField(adminUser, "id", UUID.randomUUID());

        orderId = UUID.randomUUID();
        placedOrder = new Order(
                customer,
                restaurant,
                OrderStatus.PLACED,
                new BigDecimal("500.00"),
                "INR",
                "Delivery Street",
                18.52,
                73.85,
                "idem-1"
        );
        ReflectionTestUtils.setField(placedOrder, "id", orderId);

        restaurantPrincipal = UserPrincipal.from(restUser);
        adminPrincipal = UserPrincipal.from(adminUser);
    }

    @Test
    void shouldRejectAcceptanceWhenPaymentIsPendingMissingOrFailed() {
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(placedOrder));
        when(restaurantRepository.findByUserId(restaurantUserId)).thenReturn(Optional.of(restaurant));

        for (PaymentEligibilityStatus ineligible : new PaymentEligibilityStatus[] {
                PaymentEligibilityStatus.NOT_FOUND,
                PaymentEligibilityStatus.PENDING,
                PaymentEligibilityStatus.FAILED
        }) {
            when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId)).thenReturn(ineligible);

            assertThatThrownBy(() -> orderStatusService.transitionStatus(
                    orderId,
                    new UpdateOrderStatusRequest(OrderStatus.ACCEPTED, "Accepting"),
                    restaurantPrincipal
            )).isInstanceOf(OrderAcceptanceNotAllowedException.class);
        }

        assertThat(placedOrder.getStatus()).isEqualTo(OrderStatus.PLACED);
        verify(orderStatusHistoryRepository, never()).save(any());
    }

    @Test
    void shouldAllowAcceptanceWhenPaymentEligibilityIsPaid() {
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(placedOrder));
        when(restaurantRepository.findByUserId(restaurantUserId)).thenReturn(Optional.of(restaurant));
        when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId)).thenReturn(PaymentEligibilityStatus.PAID);
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse response = orderStatusService.transitionStatus(
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.ACCEPTED, "Kitchen confirmed"),
                restaurantPrincipal
        );

        assertThat(response.status()).isEqualTo(OrderStatus.ACCEPTED);
        verify(orderStatusHistoryRepository).save(any(OrderStatusHistory.class));
    }

    @Test
    void shouldPreventAdminFromBypassingPaymentEligibilityOnAccept() {
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(placedOrder));
        when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .thenReturn(PaymentEligibilityStatus.NOT_FOUND);

        assertThatThrownBy(() -> orderStatusService.transitionStatus(
                orderId,
                new UpdateOrderStatusRequest(OrderStatus.ACCEPTED, "Admin override attempt"),
                adminPrincipal
        )).isInstanceOf(OrderAcceptanceNotAllowedException.class);

        verify(orderStatusHistoryRepository, never()).save(any());
    }
}
