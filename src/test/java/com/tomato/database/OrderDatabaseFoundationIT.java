package com.tomato.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.entity.OrderIdempotency;
import com.tomato.order.entity.OrderItem;
import com.tomato.order.entity.OrderStatusHistory;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class OrderDatabaseFoundationIT extends BasePostgresIT {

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
    private OrderItemRepository orderItemRepository;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderIdempotencyRepository orderIdempotencyRepository;

    @BeforeEach
    @AfterEach
    void cleanup() {
        orderIdempotencyRepository.deleteAll();
        orderStatusHistoryRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldApplyV2MigrationWithRequiredTablesAndIndexes() {
        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(flyway.info().applied()[1].getVersion().getVersion()).isEqualTo("2");

        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String.class
        );
        assertThat(tables).contains("orders", "order_items", "order_status_history", "order_idempotency");

        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
                String.class
        );
        assertThat(indexes).contains(
                "idx_orders_customer_id",
                "idx_orders_restaurant_id",
                "idx_orders_status",
                "idx_orders_created_at",
                "uq_order_idempotency_customer_key"
        );
    }

    @Test
    void shouldPersistOrderEntitiesAndEnforceIdempotencyUniqueConstraint() {
        User custUser = userRepository.save(new User(
                "Cust", "order-db-cust@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.CUSTOMER, "9876543210"
        ));
        Customer customer = customerRepository.save(new Customer(custUser));

        User restUser = userRepository.save(new User(
                "Rest", "order-db-rest@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.RESTAURANT, "9876543211"
        ));
        Restaurant restaurant = restaurantRepository.save(new Restaurant(restUser, "Dosa Point", "MG Road", 18.52, 73.85));

        Order order = new Order(
                customer,
                restaurant,
                OrderStatus.PLACED,
                new BigDecimal("600.00"),
                "INR",
                "Sample Address",
                19.8762,
                75.3433,
                "idem-key-1"
        );
        order.addItem(new OrderItem("Paneer Pizza", 2, new BigDecimal("250.00"), new BigDecimal("500.00")));
        order.addItem(new OrderItem("Cold Coffee", 1, new BigDecimal("100.00"), new BigDecimal("100.00")));
        Order savedOrder = orderRepository.saveAndFlush(order);

        orderStatusHistoryRepository.saveAndFlush(
                new OrderStatusHistory(savedOrder, null, OrderStatus.PLACED, custUser.getId(), "Order placed")
        );
        orderIdempotencyRepository.saveAndFlush(
                new OrderIdempotency(customer.getId(), "idem-key-1", "a".repeat(64), savedOrder.getId(), 201)
        );

        assertThat(orderRepository.findWithItemsById(savedOrder.getId()))
                .isPresent()
                .get()
                .satisfies(found -> assertThat(found.getItems()).hasSize(2));

        assertThatThrownBy(() -> orderIdempotencyRepository.saveAndFlush(
                new OrderIdempotency(customer.getId(), "idem-key-1", "b".repeat(64), savedOrder.getId(), 201)
        )).isInstanceOf(DataIntegrityViolationException.class);
    }
}
