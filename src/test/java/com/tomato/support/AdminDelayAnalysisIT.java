package com.tomato.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class AdminDelayAnalysisIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private DispatchHistoryRepository dispatchHistoryRepository;
    @Autowired
    private DispatchOfferRepository offerRepository;
    @Autowired
    private DispatchOutboxEventRepository outboxRepository;
    @Autowired
    private DispatchWorkflowRepository workflowRepository;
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

    @BeforeEach
    @AfterEach
    void cleanup() {
        redisTemplate.delete(List.of(
                locationProperties.geoKey(),
                locationProperties.lastSeenKey(),
                locationProperties.availabilityKey()
        ));
        dispatchHistoryRepository.deleteAll();
        offerRepository.deleteAll();
        outboxRepository.deleteAll();
        workflowRepository.deleteAll();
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
    void shouldClassifyRealDbDelaysAndRestrictAdminEndpointToAdminsOnly() throws Exception {
        String custToken = registerAndLogin("Ops Cust", "ops-c@test.com", "CUSTOMER", Map.of());
        registerAndLogin("Ops Rest", "ops-r@test.com", "RESTAURANT", Map.of(
                "restaurantName", "Ops Kitchen", "address", "Center", "latitude", 19.8762, "longitude", 75.3433
        ));
        registerAndLogin("Ops Rider", "ops-rid@test.com", "RIDER", Map.of("capacity", 2));
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        UUID restId = restaurantRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("ops-r@test.com").orElseThrow().getId()
        ).orElseThrow().getId();
        UUID riderId = riderRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("ops-rid@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        UUID orderId = createOrder(custToken, restId, "ops-k-1");

        // Customer & unauthenticated blocked
        mockMvc.perform(get("/api/admin/orders/" + orderId + "/delay-analysis"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/orders/" + orderId + "/delay-analysis")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden());

        // 1. Fresh PLACED order -> UNKNOWN
        mockMvc.perform(get("/api/admin/orders/" + orderId + "/delay-analysis")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.classification").value("UNKNOWN"))
                .andExpect(jsonPath("$.data.confidence").value("UNKNOWN"));

        // 2. ACCEPTED order lingering > 25 min -> RESTAURANT_PREPARATION_DELAY
        Order order = orderRepository.findById(orderId).orElseThrow();
        order.setStatus(OrderStatus.ACCEPTED);
        orderRepository.saveAndFlush(order);
        jdbcTemplate.update(
                "UPDATE order_status_history SET created_at = NOW() - INTERVAL '30 minutes' WHERE order_id = ?",
                orderId
        );
        mockMvc.perform(get("/api/admin/orders/" + orderId + "/delay-analysis")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.classification").value("RESTAURANT_PREPARATION_DELAY"))
                .andExpect(jsonPath("$.data.confidence").value("MEDIUM"));

        // 3. READY unassigned with 2 expired offers -> RIDER_ACCEPTANCE_DELAY (HIGH)
        order.setStatus(OrderStatus.READY);
        orderRepository.saveAndFlush(order);
        DispatchWorkflow wf = workflowRepository.saveAndFlush(
                new DispatchWorkflow(order, DispatchWorkflowStatus.OFFERING, 10, Instant.now().minusSeconds(180))
        );
        Rider rider = riderRepository.findById(riderId).orElseThrow();
        offerRepository.saveAndFlush(new DispatchOffer(
                wf, order, rider, DispatchOfferStatus.EXPIRED, 1,
                Instant.now().minusSeconds(180), Instant.now().minusSeconds(150)
        ));
        offerRepository.saveAndFlush(new DispatchOffer(
                wf, order, rider, DispatchOfferStatus.EXPIRED, 2,
                Instant.now().minusSeconds(120), Instant.now().minusSeconds(90)
        ));
        mockMvc.perform(get("/api/admin/orders/" + orderId + "/delay-analysis")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.classification").value("RIDER_ACCEPTANCE_DELAY"))
                .andExpect(jsonPath("$.data.confidence").value("HIGH"));

        // 4. Assigned PICKED_UP with no Redis heartbeat -> RIDER_LOCATION_STALE
        order.setAssignedRider(rider);
        order.setAssignedAt(Instant.now().minusSeconds(120));
        order.setStatus(OrderStatus.PICKED_UP);
        orderRepository.saveAndFlush(order);
        mockMvc.perform(get("/api/admin/orders/" + orderId + "/delay-analysis")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.classification").value("RIDER_LOCATION_STALE"));
    }

    private UUID createOrder(String customerToken, UUID restaurantId, String key) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "restaurant_id", restaurantId.toString(),
                "items", List.of(Map.of("item_name", "Curry", "quantity", 1, "unit_price", new BigDecimal("280.00"))),
                "delivery_address", "Ops Lane 5",
                "delivery_latitude", 19.9000,
                "delivery_longitude", 75.3433
        ));
        MvcResult res = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("id").asText());
    }

    private String registerAndLogin(String name, String email, String role, Map<String, Object> extraFields)
            throws Exception {
        var payload = new java.util.HashMap<String, Object>();
        payload.put("name", name);
        payload.put("email", email);
        payload.put("password", "StrongPassword123");
        payload.put("phone", "9876543210");
        payload.put("role", role);
        payload.putAll(extraFields);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated());
        return login(email, "StrongPassword123");
    }

    private String login(String email, String password) throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(loginRes.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();
    }
}
