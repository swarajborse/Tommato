package com.tomato.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchOutboxEventType;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

class DispatchDatabaseFoundationIT extends BasePostgresIT {

    @Autowired
    private Flyway flyway;
    @Autowired
    private DispatchOutboxEventRepository outboxRepository;
    @Autowired
    private DispatchOfferRepository offerRepository;
    @Autowired
    private DispatchWorkflowRepository workflowRepository;
    @Autowired
    private DispatchHistoryRepository historyRepository;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private RestaurantRepository restaurantRepository;
    @Autowired
    private RiderRepository riderRepository;
    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    @AfterEach
    void cleanup() {
        historyRepository.deleteAll();
        offerRepository.deleteAll();
        outboxRepository.deleteAll();
        workflowRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldApplyV5MigrationAndEnforceSingleWorkflowOutboxDedupeAndSinglePendingOrAcceptedOfferPerOrder() {
        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(5);

        User custUser = userRepository.save(new User("C", "d5c@example.com", "hash0000000000000000000000000000", Role.CUSTOMER, "9876543210"));
        Customer customer = customerRepository.save(new Customer(custUser));

        User restUser = userRepository.save(new User("R", "d5r@example.com", "hash0000000000000000000000000000", Role.RESTAURANT, "9876543211"));
        Restaurant restaurant = restaurantRepository.save(new Restaurant(restUser, "D5 Kitchen", "MG Rd", 19.87, 75.34));

        User r1User = userRepository.save(new User("Rider 1", "d5r1@example.com", "hash0000000000000000000000000000", Role.RIDER, "9876543212"));
        Rider r1 = riderRepository.save(new Rider(r1User, 2));

        User r2User = userRepository.save(new User("Rider 2", "d5r2@example.com", "hash0000000000000000000000000000", Role.RIDER, "9876543213"));
        Rider r2 = riderRepository.save(new Rider(r2User, 2));

        Order order = orderRepository.saveAndFlush(new Order(
                customer, restaurant, OrderStatus.READY, new BigDecimal("400.00"), "INR", "Addr", 19.88, 75.35, "d5-key"
        ));

        Instant now = Instant.now();
        DispatchWorkflow wf = workflowRepository.saveAndFlush(
                new DispatchWorkflow(order, DispatchWorkflowStatus.PENDING, 10, now)
        );

        // Second workflow for same order rejected
        assertThatThrownBy(() -> workflowRepository.saveAndFlush(
                new DispatchWorkflow(order, DispatchWorkflowStatus.PENDING, 10, now)
        )).isInstanceOf(DataIntegrityViolationException.class);

        // Duplicate outbox dedupe key rejected
        outboxRepository.saveAndFlush(new DispatchOutboxEvent(
                order, DispatchOutboxEventType.ORDER_READY, "ORDER_READY:" + order.getId(), now
        ));
        assertThatThrownBy(() -> outboxRepository.saveAndFlush(new DispatchOutboxEvent(
                order, DispatchOutboxEventType.ORDER_READY, "ORDER_READY:" + order.getId(), now
        ))).isInstanceOf(DataIntegrityViolationException.class);

        // Second PENDING offer for same order rejected by partial unique index uq_dispatch_offers_one_pending_per_order
        DispatchOffer pending1 = offerRepository.saveAndFlush(new DispatchOffer(
                wf, order, r1, DispatchOfferStatus.PENDING, 1, now, now.plusSeconds(30)
        ));
        assertThatThrownBy(() -> offerRepository.saveAndFlush(new DispatchOffer(
                wf, order, r2, DispatchOfferStatus.PENDING, 2, now, now.plusSeconds(30)
        ))).isInstanceOf(DataIntegrityViolationException.class);

        // Once pending1 is ACCEPTED, a second ACCEPTED offer on the same order is also rejected
        pending1.setStatus(DispatchOfferStatus.ACCEPTED);
        pending1.setRespondedAt(now);
        offerRepository.saveAndFlush(pending1);

        assertThatThrownBy(() -> offerRepository.saveAndFlush(new DispatchOffer(
                wf, order, r2, DispatchOfferStatus.ACCEPTED, 3, now, now.plusSeconds(30)
        ))).isInstanceOf(DataIntegrityViolationException.class);
    }
}
