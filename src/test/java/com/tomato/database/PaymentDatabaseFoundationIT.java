package com.tomato.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.entity.PaymentWebhookEvent;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.enums.WebhookProcessingStatus;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class PaymentDatabaseFoundationIT extends BasePostgresIT {

    @Autowired
    private Flyway flyway;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private RestaurantRepository restaurantRepository;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private PaymentRepository paymentRepository;
    @Autowired
    private PaymentWebhookEventRepository webhookEventRepository;
    @Autowired
    private PaymentWebhookAttemptRepository webhookAttemptRepository;

    @BeforeEach
    @AfterEach
    void cleanup() {
        webhookAttemptRepository.deleteAll();
        webhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldApplyV3MigrationWithPaymentTablesAndPartialUniqueIndexes() {
        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(3);
        assertThat(flyway.info().applied()[2].getVersion().getVersion()).isEqualTo("3");

        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String.class
        );
        assertThat(tables).contains("payments", "payment_webhook_events", "payment_webhook_attempts");

        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
                String.class
        );
        assertThat(indexes).contains(
                "idx_payments_order_id",
                "uq_payments_order_succeeded",
                "uq_payments_provider_payment_id",
                "uq_payment_webhook_events_provider_event_id"
        );
    }

    @Test
    void shouldPreventMultipleSucceededPaymentsPerOrderAndDuplicateProviderIdsAndEventIds() {
        User custUser = userRepository.save(new User(
                "Pay Cust", "pay-db-cust@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.CUSTOMER, "9876543210"
        ));
        Customer customer = customerRepository.save(new Customer(custUser));

        User restUser = userRepository.save(new User(
                "Pay Rest", "pay-db-rest@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.RESTAURANT, "9876543211"
        ));
        Restaurant restaurant = restaurantRepository.save(new Restaurant(restUser, "Spice", "Street", 18.52, 73.85));

        Order order = orderRepository.saveAndFlush(new Order(
                customer, restaurant, OrderStatus.PLACED, new BigDecimal("600.00"),
                "INR", "Delivery Street", 19.87, 75.34, "pay-db-idem-1"
        ));

        // Multiple FAILED payments allowed, but at most one SUCCEEDED payment per order
        paymentRepository.saveAndFlush(new Payment(
                order, "MOCK", "mock_pay_failed_1", new BigDecimal("600.00"), "INR", PaymentStatus.FAILED
        ));

        Payment succeeded = new Payment(
                order, "MOCK", "mock_pay_success_1", new BigDecimal("600.00"), "INR", PaymentStatus.SUCCEEDED
        );
        succeeded.setPaidAt(Instant.now());
        paymentRepository.saveAndFlush(succeeded);

        Payment duplicateSucceeded = new Payment(
                order, "MOCK", "mock_pay_success_2", new BigDecimal("600.00"), "INR", PaymentStatus.SUCCEEDED
        );
        duplicateSucceeded.setPaidAt(Instant.now());
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(duplicateSucceeded))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Unique non-null provider_payment_id enforced
        Order secondOrder = orderRepository.saveAndFlush(new Order(
                customer, restaurant, OrderStatus.PLACED, new BigDecimal("300.00"),
                "INR", "Delivery Street", 19.87, 75.34, "pay-db-idem-2"
        ));
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(new Payment(
                secondOrder, "MOCK", "mock_pay_success_1", new BigDecimal("300.00"), "INR", PaymentStatus.PENDING
        ))).isInstanceOf(DataIntegrityViolationException.class);

        // Unique provider_event_id enforced
        webhookEventRepository.saveAndFlush(new PaymentWebhookEvent(
                "evt_unique_1", "payment.succeeded", "a".repeat(64), WebhookProcessingStatus.PROCESSED
        ));
        assertThatThrownBy(() -> webhookEventRepository.saveAndFlush(new PaymentWebhookEvent(
                "evt_unique_1", "payment.succeeded", "a".repeat(64), WebhookProcessingStatus.RECEIVED
        ))).isInstanceOf(DataIntegrityViolationException.class);
    }
}
