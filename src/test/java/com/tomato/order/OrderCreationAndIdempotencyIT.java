package com.tomato.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class OrderCreationAndIdempotencyIT extends BasePostgresIT {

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

    private String customerToken;
    private String secondCustomerToken;
    private String restaurantToken;
    private String riderToken;
    private String adminToken;
    private UUID restaurantId;
    private UUID inactiveRestaurantId;

    @BeforeEach
    void setUp() throws Exception {
        cleanup();

        customerToken = registerAndLogin("Order Customer", "ord-cust@example.com", "CUSTOMER");
        secondCustomerToken = registerAndLogin("Other Customer", "ord-cust2@example.com", "CUSTOMER");
        restaurantToken = registerAndLogin("Rest Owner", "ord-rest@example.com", "RESTAURANT");
        riderToken = registerAndLogin("Rider User", "ord-rider@example.com", "RIDER");
        adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        var restUser = userRepository.findByEmailIgnoreCase("ord-rest@example.com").orElseThrow();
        restaurantId = restaurantRepository.findByUserId(restUser.getId()).orElseThrow().getId();

        registerAndLogin("Inactive Rest Owner", "ord-rest-inactive@example.com", "RESTAURANT");
        var inactiveUser = userRepository.findByEmailIgnoreCase("ord-rest-inactive@example.com").orElseThrow();
        Restaurant inactiveRest = restaurantRepository.findByUserId(inactiveUser.getId()).orElseThrow();
        inactiveRest.setActive(false);
        inactiveRestaurantId = restaurantRepository.save(inactiveRest).getId();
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
    void shouldCreateOrderCalculateServerTotalAndEnforceRoleAndValidationRules() throws Exception {
        // Tamper attempt: client passes total=1.00 and fake customer_id; server must ignore both
        String payload = """
                {
                  "restaurant_id": "%s",
                  "customer_id": "%s",
                  "total": 1.00,
                  "items": [
                    {"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00},
                    {"item_name": "Cold Coffee", "quantity": 1, "unit_price": 100.00}
                  ],
                  "delivery_address": "Sample delivery address",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantId, UUID.randomUUID());

        MvcResult result = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "create-order-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andExpect(jsonPath("$.data.status").value("PLACED"))
                .andExpect(jsonPath("$.data.total").value(600.00))
                .andExpect(jsonPath("$.data.currency").value("INR"))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andReturn();

        UUID orderId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());
        var history = orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getPreviousStatus()).isNull();
        assertThat(history.get(0).getNewStatus()).isEqualTo(OrderStatus.PLACED);

        // Non-customer roles rejected
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .header("Idempotency-Key", "rest-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .header("Idempotency-Key", "rider-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header("Idempotency-Key", "admin-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden());

        // Missing or blank Idempotency-Key rejected
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest());

        // Non-existent restaurant rejected
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "unknown-rest-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload.replace(restaurantId.toString(), UUID.randomUUID().toString())))
                .andExpect(status().isNotFound());

        // Inactive restaurant rejected
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "inactive-rest-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload.replace(restaurantId.toString(), inactiveRestaurantId.toString())))
                .andExpect(status().isBadRequest());

        // Empty items, negative quantity, invalid price rejected
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "bad-items-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [],
                                  "delivery_address": "Sample delivery address",
                                  "delivery_latitude": 19.8762,
                                  "delivery_longitude": 75.3433
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "bad-qty-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [{"item_name": "Pizza", "quantity": -1, "unit_price": 100.00}],
                                  "delivery_address": "Sample delivery address",
                                  "delivery_latitude": 19.8762,
                                  "delivery_longitude": 75.3433
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "bad-price-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [{"item_name": "Pizza", "quantity": 1, "unit_price": 0.00}],
                                  "delivery_address": "Sample delivery address",
                                  "delivery_latitude": 19.8762,
                                  "delivery_longitude": 75.3433
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shouldHandleIdempotentReplayConflictDifferentKeysAndCustomerScoping() throws Exception {
        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00}],
                  "delivery_address": "Sample delivery address",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantId);

        MvcResult first = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "same-key-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();
        String firstId = objectMapper.readTree(first.getResponse().getContentAsString()).path("data").path("id").asText();

        // Replay with identical key and equivalent payload (250.0 vs 250.00)
        MvcResult replay = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "same-key-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload.replace("250.00", "250.0")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(firstId))
                .andReturn();
        assertThat(replay.getResponse().getContentAsString()).contains(firstId);
        assertThat(orderRepository.count()).isEqualTo(1);

        // Same key + different payload -> 409 Conflict
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "same-key-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload.replace("\"quantity\": 2", "\"quantity\": 3")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
        assertThat(orderRepository.count()).isEqualTo(1);

        // Different key -> creates new order
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "different-key-02")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());
        assertThat(orderRepository.count()).isEqualTo(2);

        // Same key used by a second customer -> creates separate order scoped per customer
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + secondCustomerToken)
                        .header("Idempotency-Key", "same-key-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());
        assertThat(orderRepository.count()).isEqualTo(3);
    }

    @Test
    void shouldCreateSingleOrderWhenConcurrentIdenticalRequestsArrive() throws Exception {
        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00}],
                  "delivery_address": "Concurrent Delivery Street",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantId);

        int threads = 8;
        CountDownLatch readyLatch = new CountDownLatch(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> {
                    HttpHeaders headers = new HttpHeaders();
                    headers.setBearerAuth(customerToken);
                    headers.setContentType(MediaType.APPLICATION_JSON);
                    headers.set("Idempotency-Key", "concurrent-identical-key");
                    readyLatch.countDown();
                    startLatch.await();
                    return restTemplate.exchange(
                            "/api/orders",
                            HttpMethod.POST,
                            new HttpEntity<>(payload, headers),
                            String.class
                    );
                });
            }

            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (Callable<ResponseEntity<String>> task : tasks) {
                futures.add(executor.submit(task));
            }
            readyLatch.await();
            startLatch.countDown();

            Set<String> orderIds = futures.stream()
                    .map(f -> {
                        try {
                            ResponseEntity<String> resp = f.get();
                            assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
                            JsonNode node = objectMapper.readTree(resp.getBody());
                            return node.path("data").path("id").asText();
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    })
                    .collect(Collectors.toSet());

            assertThat(orderIds).hasSize(1);
            assertThat(orderRepository.count()).isEqualTo(1);
            assertThat(orderIdempotencyRepository.count()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldHandleConcurrentConflictingPayloadsWithSameIdempotencyKey() throws Exception {
        String payloadA = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "Paneer Pizza", "quantity": 1, "unit_price": 250.00}],
                  "delivery_address": "Conflict Street",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantId);
        String payloadB = payloadA.replace("\"quantity\": 1", "\"quantity\": 4");

        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<HttpStatus> callA = () -> submitConcurrent(payloadA, "concurrent-conflict-key", readyLatch, startLatch);
            Callable<HttpStatus> callB = () -> submitConcurrent(payloadB, "concurrent-conflict-key", readyLatch, startLatch);

            Future<HttpStatus> futureA = executor.submit(callA);
            Future<HttpStatus> futureB = executor.submit(callB);
            readyLatch.await();
            startLatch.countDown();

            List<HttpStatus> statuses = List.of(futureA.get(), futureB.get());
            assertThat(statuses).containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
            assertThat(orderRepository.count()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private HttpStatus submitConcurrent(
            String payload,
            String idempotencyKey,
            CountDownLatch readyLatch,
            CountDownLatch startLatch
    ) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(customerToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", idempotencyKey);
        readyLatch.countDown();
        startLatch.await();
        ResponseEntity<String> response = restTemplate.exchange(
                "/api/orders",
                HttpMethod.POST,
                new HttpEntity<>(payload, headers),
                String.class
        );
        return HttpStatus.valueOf(response.getStatusCode().value());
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
