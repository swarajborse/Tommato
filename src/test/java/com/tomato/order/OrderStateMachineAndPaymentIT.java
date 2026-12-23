package com.tomato.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.entity.OrderStatusHistory;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.order.service.OrderPaymentEligibilityChecker;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class OrderStateMachineAndPaymentIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private OrderIdempotencyRepository orderIdempotencyRepository;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderItemRepository orderItemRepository;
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

    @MockitoBean
    private OrderPaymentEligibilityChecker paymentEligibilityChecker;

    private String customerToken;
    private String restaurantToken;
    private String riderToken;
    private String adminToken;
    private UUID restaurantId;

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        when(paymentEligibilityChecker.checkAcceptanceEligibility(any()))
                .thenReturn(PaymentEligibilityStatus.NOT_FOUND);

        customerToken = registerAndLogin("SM Customer", "sm-cust@example.com", "CUSTOMER");
        restaurantToken = registerAndLogin("SM Rest", "sm-rest@example.com", "RESTAURANT");
        riderToken = registerAndLogin("SM Rider", "sm-rider@example.com", "RIDER");
        adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        var restUser = userRepository.findByEmailIgnoreCase("sm-rest@example.com").orElseThrow();
        restaurantId = restaurantRepository.findByUserId(restUser.getId()).orElseThrow().getId();
    }

    @AfterEach
    void cleanup() {
        orderIdempotencyRepository.deleteAll();
        orderStatusHistoryRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldBlockAcceptanceUntilPaidAndEnforceAllLifecycleTransitions() throws Exception {
        UUID orderId = createSampleOrder("sm-key-1");

        // Unpaid (NOT_FOUND, PENDING, FAILED) cannot be accepted -> 409 and no history added
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\", \"reason\": \"Accept unpaid\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .thenReturn(PaymentEligibilityStatus.FAILED);
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\", \"reason\": \"Accept failed\"}"))
                .andExpect(status().isConflict());

        assertThat(orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId)).hasSize(1);

        // Illegal jump PLACED -> READY rejected with 409
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"READY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_ORDER_STATE"));

        // Illegal jump PLACED -> DELIVERED rejected with 409 (admin)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"DELIVERED\", \"reason\": \"Skip\"}"))
                .andExpect(status().isConflict());

        // Paid order can transition PLACED -> ACCEPTED -> READY
        when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .thenReturn(PaymentEligibilityStatus.PAID);

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\", \"reason\": \"Payment verified\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"READY\", \"reason\": \"Prepared\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY"));

        // READY -> PLACED rejected 409
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"PLACED\", \"reason\": \"Revert\"}"))
                .andExpect(status().isConflict());

        // READY -> PICKED_UP not allowed via restaurant access (403)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"PICKED_UP\"}"))
                .andExpect(status().isForbidden());

        // Customer cannot cancel once READY (409)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\", \"reason\": \"Too late\"}"))
                .andExpect(status().isConflict());

        // Rider cannot transition status (403)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"PICKED_UP\"}"))
                .andExpect(status().isForbidden());

        // Admin cancel READY requires non-blank reason
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\"}"))
                .andExpect(status().isBadRequest());

        // Admin cancels READY before rider dispatch
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\", \"reason\": \"Customer support override before dispatch\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

        // CANCELLED -> ACCEPTED rejected with 409
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isConflict());

        List<OrderStatusHistory> history = orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
        assertThat(history).extracting(OrderStatusHistory::getNewStatus)
                .containsExactly(OrderStatus.PLACED, OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.CANCELLED);
        assertThat(history).extracting(OrderStatusHistory::getPreviousStatus)
                .containsExactly(null, OrderStatus.PLACED, OrderStatus.ACCEPTED, OrderStatus.READY);
    }

    @Test
    void shouldRejectCancellationAndTransitionsFromPickedUpAndDeliveredStates() throws Exception {
        UUID orderId = createSampleOrder("sm-picked-deliv-1");

        // Simulate order already PICKED_UP (Phase 5 dispatch state) to verify Phase 2 invariants
        Order order = orderRepository.findById(orderId).orElseThrow();
        order.setStatus(OrderStatus.PICKED_UP);
        orderRepository.saveAndFlush(order);

        // PICKED_UP -> DELIVERED is not allowed via restaurant access (403)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"DELIVERED\"}"))
                .andExpect(status().isForbidden());

        // PICKED_UP -> CANCELLED rejected with 409 for customer & admin
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\", \"reason\": \"Cancel\"}"))
                .andExpect(status().isConflict());

        // Simulate DELIVERED
        order.setStatus(OrderStatus.DELIVERED);
        orderRepository.saveAndFlush(order);

        // DELIVERED -> CANCELLED and DELIVERED -> ACCEPTED rejected with 409
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\"}"))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void shouldSerializeConcurrentAcceptRequestsWithoutCorruptingHistory() throws Exception {
        UUID orderId = createSampleOrder("sm-concurrent-accept-1");
        when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .thenReturn(PaymentEligibilityStatus.PAID);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<HttpStatus> acceptTask = () -> sendStatusTransition(
                    orderId, restaurantToken, "{\"status\":\"ACCEPTED\",\"reason\":\"Concurrent accept\"}", ready, start
            );
            Future<HttpStatus> f1 = executor.submit(acceptTask);
            Future<HttpStatus> f2 = executor.submit(acceptTask);
            ready.await();
            start.countDown();

            List<HttpStatus> outcomes = List.of(f1.get(), f2.get());
            assertThat(outcomes).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);

            List<OrderStatusHistory> history = orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
            assertThat(history).hasSize(2);
            assertThat(history.get(0).getNewStatus()).isEqualTo(OrderStatus.PLACED);
            assertThat(history.get(1).getPreviousStatus()).isEqualTo(OrderStatus.PLACED);
            assertThat(history.get(1).getNewStatus()).isEqualTo(OrderStatus.ACCEPTED);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldSerializeConcurrentAcceptAndCancelRequestsWithConsistentHistoryChain() throws Exception {
        UUID orderId = createSampleOrder("sm-concurrent-cancel-1");
        when(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .thenReturn(PaymentEligibilityStatus.PAID);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<HttpStatus> acceptFuture = executor.submit(() -> sendStatusTransition(
                    orderId, restaurantToken, "{\"status\":\"ACCEPTED\",\"reason\":\"Kitchen accept\"}", ready, start
            ));
            Future<HttpStatus> cancelFuture = executor.submit(() -> sendStatusTransition(
                    orderId, customerToken, "{\"status\":\"CANCELLED\",\"reason\":\"Customer cancel\"}", ready, start
            ));
            ready.await();
            start.countDown();

            HttpStatus acceptStatus = acceptFuture.get();
            HttpStatus cancelStatus = cancelFuture.get();
            assertThat(cancelStatus).isEqualTo(HttpStatus.OK);
            assertThat(acceptStatus).isIn(HttpStatus.OK, HttpStatus.CONFLICT);

            Order finalOrder = orderRepository.findById(orderId).orElseThrow();
            assertThat(finalOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);

            List<OrderStatusHistory> history = orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
            for (int i = 1; i < history.size(); i++) {
                assertThat(history.get(i).getPreviousStatus()).isEqualTo(history.get(i - 1).getNewStatus());
            }
            assertThat(history.get(history.size() - 1).getNewStatus()).isEqualTo(OrderStatus.CANCELLED);
        } finally {
            executor.shutdownNow();
        }
    }

    private HttpStatus sendStatusTransition(
            UUID orderId,
            String bearerToken,
            String jsonBody,
            CountDownLatch ready,
            CountDownLatch start
    ) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(bearerToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        ready.countDown();
        start.await();
        ResponseEntity<String> response = restTemplate.exchange(
                "/api/orders/" + orderId + "/status",
                HttpMethod.POST,
                new HttpEntity<>(jsonBody, headers),
                String.class
        );
        return HttpStatus.valueOf(response.getStatusCode().value());
    }

    private UUID createSampleOrder(String idempotencyKey) throws Exception {
        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00}],
                  "delivery_address": "123 Lifecycle Street",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantId);

        MvcResult result = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();

        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());
    }

    private String registerAndLogin(String name, String email, String role) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "email", email,
                                "password", "StrongPassword123",
                                "phone", "9876543210",
                                "role", role
                        ))))
                .andExpect(status().isCreated());
        return login(email, "StrongPassword123");
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("accessToken")
                .asText();
    }
}
