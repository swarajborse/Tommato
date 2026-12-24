package com.tomato.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.dispatch.service.DispatchExpirationService;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
class RiderOfferLifecycleIT extends BasePostgresIT {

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
    private DispatchOfferRepository offerRepository;
    @Autowired
    private DispatchWorkflowRepository workflowRepository;
    @Autowired
    private DispatchOutboxEventRepository outboxRepository;
    @Autowired
    private DispatchHistoryRepository historyRepository;
    @Autowired
    private DispatchExpirationService expirationService;
    @Autowired
    private DispatchWorkerService workerService;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private OrderItemRepository orderItemRepository;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderIdempotencyRepository orderIdempotencyRepository;
    @Autowired
    private PaymentRepository paymentRepository;
    @Autowired
    private PaymentWebhookEventRepository webhookEventRepository;
    @Autowired
    private PaymentWebhookAttemptRepository webhookAttemptRepository;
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
        historyRepository.deleteAll();
        offerRepository.deleteAll();
        outboxRepository.deleteAll();
        workflowRepository.deleteAll();
        webhookAttemptRepository.deleteAll();
        webhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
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
    void shouldDispatchReadyOrderAsyncCascadeRejectAndExpireAndDeliverWithCapacityRelease() throws Exception {
        String customerToken = registerAndLogin("Customer One", "lc-cust@test.com", "CUSTOMER", Map.of());
        String restaurantToken = registerAndLogin(
                "Restaurant One", "lc-rest@test.com", "RESTAURANT",
                Map.of(
                        "restaurantName", "Aurangabad Kitchen",
                        "address", "Connaught Place",
                        "latitude", 19.8762,
                        "longitude", 75.3433
                )
        );
        UUID restaurantId = getRestaurantIdByEmail("lc-rest@test.com");

        String nearToken = registerAndLogin("Near Rider", "lc-near@test.com", "RIDER", Map.of("capacity", 1));
        String midToken = registerAndLogin("Mid Rider", "lc-mid@test.com", "RIDER", Map.of("capacity", 2));
        String farToken = registerAndLogin("Far Rider", "lc-far@test.com", "RIDER", Map.of("capacity", 1));

        UUID nearRiderId = getRiderId(nearToken);
        UUID midRiderId = getRiderId(midToken);
        UUID farRiderId = getRiderId(farToken);

        // Ping locations: Near (~0.1 km), Mid (~1.2 km), Far (~2.8 km)
        updateLocation(nearToken, nearRiderId, 19.8768, 75.3433);
        updateLocation(midToken, midRiderId, 19.8860, 75.3433);
        updateLocation(farToken, farRiderId, 19.9000, 75.3433);

        UUID orderId = createAndPayAndMarkReadyOrder(customerToken, restaurantToken, restaurantId, "lc-order-1");

        // Async dispatch worker creates first offer for nearest rider
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId);
            assertThat(offers).hasSize(1);
            assertThat(offers.getFirst().getRider().getId()).isEqualTo(nearRiderId);
            assertThat(offers.getFirst().getStatus()).isEqualTo(DispatchOfferStatus.PENDING);
        });

        DispatchOffer offer1 = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst();

        // Authorization & customer PII checks on GET /api/riders/{id}/offers
        mockMvc.perform(get("/api/riders/" + nearRiderId + "/offers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/riders/" + nearRiderId + "/offers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + midToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/riders/" + nearRiderId + "/offers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + nearToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.offers[0].offer_id").value(offer1.getId().toString()))
                .andExpect(jsonPath("$.data.offers[0].order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.data.offers[0].customer_id").doesNotExist())
                .andExpect(jsonPath("$.data.offers[0].delivery_address").doesNotExist());

        // Rider 1 rejects offer -> async cascades to Mid Rider
        mockMvc.perform(post("/api/riders/" + nearRiderId + "/offers/" + offer1.getId() + "/reject")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + nearToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId);
            assertThat(offers).hasSize(2);
            assertThat(offers.get(1).getRider().getId()).isEqualTo(midRiderId);
            assertThat(offers.get(1).getStatus()).isEqualTo(DispatchOfferStatus.PENDING);
        });

        DispatchOffer offer2 = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).get(1);

        // Simulate offer2 passing expires_at BEFORE background sweeper runs -> late accept must return 409 OFFER_EXPIRED
        jdbcTemplate.update(
                "UPDATE dispatch_offers SET expires_at = NOW() - INTERVAL '5 seconds' WHERE id = ?",
                offer2.getId()
        );
        mockMvc.perform(post("/api/riders/" + midRiderId + "/offers/" + offer2.getId() + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + midToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("OFFER_EXPIRED"));

        // Expiration sweep marks offer2 EXPIRED & cascades to Far Rider (Near and Mid excluded)
        expirationService.expireDueOffers();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId);
            assertThat(offers).hasSize(3);
            assertThat(offers.get(1).getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
            assertThat(offers.get(2).getRider().getId()).isEqualTo(farRiderId);
            assertThat(offers.get(2).getStatus()).isEqualTo(DispatchOfferStatus.PENDING);
        });

        DispatchOffer offer3 = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).get(2);

        // Far Rider accepts offer3
        mockMvc.perform(post("/api/riders/" + farRiderId + "/offers/" + offer3.getId() + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + farToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.offer_id").value(offer3.getId().toString()))
                .andExpect(jsonPath("$.data.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.data.rider_id").value(farRiderId.toString()))
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"));

        // Verify Far Rider is assigned and capacity 1/1 -> BUSY
        Rider assignedFarRider = riderRepository.findById(farRiderId).orElseThrow();
        assertThat(assignedFarRider.getAssignedOrderCount()).isEqualTo(1);
        assertThat(assignedFarRider.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.BUSY);

        // Assigned rider can inspect order and transition READY -> PICKED_UP -> DELIVERED; unassigned rider still gets 403
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + nearToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + farToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigned_rider_id").value(farRiderId.toString()));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + farToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"PICKED_UP\", \"reason\": \"Picked up from restaurant\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PICKED_UP"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + farToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"DELIVERED\", \"reason\": \"Handed over to customer\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DELIVERED"));

        // Verify capacity released once on DELIVERED
        Rider releasedFarRider = riderRepository.findById(farRiderId).orElseThrow();
        assertThat(releasedFarRider.getAssignedOrderCount()).isEqualTo(0);
        assertThat(releasedFarRider.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.AVAILABLE);

        Order deliveredOrder = orderRepository.findById(orderId).orElseThrow();
        assertThat(deliveredOrder.isCapacityReleased()).isTrue();
        assertThat(workflowRepository.findByOrderId(orderId).orElseThrow().getStatus())
                .isEqualTo(DispatchWorkflowStatus.ASSIGNED);

        List<DispatchHistory> history = historyRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
        assertThat(history).extracting(DispatchHistory::getEventType).contains(
                DispatchHistoryEventType.WORKFLOW_CREATED,
                DispatchHistoryEventType.OFFER_CREATED,
                DispatchHistoryEventType.OFFER_REJECTED,
                DispatchHistoryEventType.OFFER_EXPIRED,
                DispatchHistoryEventType.OFFER_ACCEPTED
        );
    }

    @Test
    void shouldMarkWorkflowExhaustedWhenNoEligibleRidersAreOnline() throws Exception {
        String customerToken = registerAndLogin("Customer Two", "ex-cust@test.com", "CUSTOMER", Map.of());
        String restaurantToken = registerAndLogin(
                "Restaurant Two", "ex-rest@test.com", "RESTAURANT",
                Map.of(
                        "restaurantName", "No Rider Cafe",
                        "address", "Station Road",
                        "latitude", 19.8762,
                        "longitude", 75.3433
                )
        );
        UUID restaurantId = getRestaurantIdByEmail("ex-rest@test.com");

        UUID orderId = createAndPayAndMarkReadyOrder(customerToken, restaurantToken, restaurantId, "ex-order-1");

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            DispatchWorkflow wf = workflowRepository.findByOrderId(orderId).orElseThrow();
            assertThat(wf.getStatus()).isEqualTo(DispatchWorkflowStatus.EXHAUSTED);
            assertThat(wf.getNextRetryAt()).isNotNull();
            assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).isEmpty();
        });

        Order order = orderRepository.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.READY);
        assertThat(order.getAssignedRider()).isNull();
    }

    private UUID createAndPayAndMarkReadyOrder(
            String customerToken,
            String restaurantToken,
            UUID restaurantId,
            String idempotencyKey
    ) throws Exception {
        MvcResult createResult = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "restaurant_id", restaurantId.toString(),
                                "items", List.of(Map.of(
                                        "item_name", "Paneer Tikka",
                                        "quantity", 1,
                                        "unit_price", new BigDecimal("350.00")
                                )),
                                "delivery_address", "42 Delivery Lane",
                                "delivery_latitude", 19.8790,
                                "delivery_longitude", 75.3450
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID orderId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString())
                        .path("data").path("id").asText()
        );

        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("order_id", orderId.toString()))))
                .andExpect(status().isCreated());

        String webhookBody = objectMapper.writeValueAsString(Map.of(
                "id", "evt_" + orderId,
                "type", "payment.succeeded",
                "data", Map.of(
                        "order_id", orderId.toString(),
                        "amount", new BigDecimal("350.00")
                )
        ));
        long ts = Instant.now().getEpochSecond();
        String sig = "t=" + ts + ",v1=" + hmacSha256Hex(TEST_WEBHOOK_SECRET, ts + "." + webhookBody);

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookBody))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\", \"reason\": \"Accepting paid order\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"READY\", \"reason\": \"Prepared for dispatch\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY"));

        return orderId;
    }

    private void updateLocation(String riderToken, UUID riderId, double lat, double lng) throws Exception {
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": " + lat + ", \"lng\": " + lng + ", \"accuracy\": 5.0}"))
                .andExpect(status().isOk());
    }

    private UUID getRiderId(String token) throws Exception {
        MvcResult meResult = mockMvc.perform(get("/api/riders/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(meResult.getResponse().getContentAsString()).path("data");
        return UUID.fromString(root.path("riderId").asText());
    }

    private UUID getRestaurantIdByEmail(String email) {
        var restUser = userRepository.findByEmailIgnoreCase(email).orElseThrow();
        Restaurant restaurant = restaurantRepository.findByUserId(restUser.getId()).orElseThrow();
        return restaurant.getId();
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

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "StrongPassword123"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();
    }

    private String hmacSha256Hex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
