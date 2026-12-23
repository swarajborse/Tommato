package com.tomato.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.tomato.customer.entity.Customer;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.payment.dto.PaymentInitiationResult;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class MockPaymentProviderTest {

    @Mock
    private PaymentRepository paymentRepository;

    @InjectMocks
    private MockPaymentProvider mockPaymentProvider;

    @Test
    void shouldInitiateWithMockProviderReferenceAndNeverAutoSucceed() {
        User custUser = new User("Cust", "c@test.com", "hash", Role.CUSTOMER, "9876543210");
        Customer customer = new Customer(custUser);
        User restUser = new User("Rest", "r@test.com", "hash", Role.RESTAURANT, "9876543211");
        Restaurant restaurant = new Restaurant(restUser, "Spice", "Road", 18.5, 73.8);

        Order order = new Order(
                customer, restaurant, OrderStatus.PLACED, new BigDecimal("600.00"),
                "INR", "Addr", 18.5, 73.8, "idem-1"
        );
        UUID orderId = UUID.randomUUID();
        ReflectionTestUtils.setField(order, "id", orderId);

        PaymentInitiationResult init = mockPaymentProvider.initiatePayment(order);
        assertThat(init.provider()).isEqualTo("MOCK");
        assertThat(init.providerPaymentId()).startsWith("mock_pay_");

        Payment pending = new Payment(order, init.provider(), init.providerPaymentId(), order.getTotal(), "INR", PaymentStatus.PENDING);
        when(paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId)).thenReturn(Optional.of(pending));

        assertThat(mockPaymentProvider.getPaymentStatus(orderId)).contains(PaymentStatus.PENDING);
    }
}
