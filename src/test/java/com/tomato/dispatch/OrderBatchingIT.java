package com.tomato.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.service.TrackingEtaCalculator;
import com.tomato.rider.dto.RiderLocationSnapshot;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "tomato.eval.enabled=true",
        "tomato.dispatch.worker-enabled=false",
        "tomato.dispatch.batching.enabled=true",
        "tomato.dispatch.batching.max-orders-per-rider=2",
        "tomato.dispatch.batching.max-pickup-distance-km=1.5",
        "tomato.dispatch.batching.max-delivery-distance-km=3.0"
})
class OrderBatchingIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private DispatchWorkerService workerService;
    @Autowired
    private DispatchOfferRepository offerRepository;
    @Autowired
    private DispatchWorkflowRepository workflowRepository;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private RiderRepository riderRepository;
    @Autowired
    private OrderTrackingService trackingService;
    @Autowired
    private TrackingEtaCalculator etaCalculator;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    @AfterEach
    void cleanup() {
        redisTemplate.delete(List.of(
                locationProperties.geoKey(),
                locationProperties.lastSeenKey(),
                locationProperties.availabilityKey()
        ));
        jdbcTemplate.execute("DELETE FROM payments WHERE order_id IN (SELECT o.id FROM orders o JOIN customers c ON c.id = o.customer_id JOIN users u ON u.id = c.user_id WHERE u.email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM orders WHERE customer_id IN (SELECT c.id FROM customers c JOIN users u ON u.id = c.user_id WHERE u.email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM customers WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM restaurants WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM riders WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM users WHERE email LIKE '%@eval.tomatolive.internal'");
    }

    @Test
    void batchesUpToTwoCompatibleOrdersCapsAtTwoDespiteHigherCapacityAdjustsEtaAndHandlesCancel() throws Exception {
        JsonNode actors = seedActors(1, 2, 3, 4);
        String riderToken = actors.get("riders").get(0).get("token").asText();
        UUID riderId = UUID.fromString(actors.get("riders").get(0).get("id").asText());
        String rest1Token = actors.get("restaurants").get(0).get("token").asText();
        UUID rest1Id = UUID.fromString(actors.get("restaurants").get(0).get("id").asText());
        String rest2Token = actors.get("restaurants").get(1).get("token").asText();
        UUID rest2Id = UUID.fromString(actors.get("restaurants").get(1).get("id").asText());
        String c1Token = actors.get("customers").get(0).get("token").asText();
        String c2Token = actors.get("customers").get(1).get("token").asText();
        String c3Token = actors.get("customers").get(2).get("token").asText();

        // Place restaurants ~0.64 km apart (<= 1.5 km)
        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8762, 75.3433, rest1Id);
        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8820, 75.3433, rest2Id);
        pingRider(riderToken, riderId, 19.8762, 75.3433);

        // Order 1 (closer drop) & Order 2 (farther drop ~1.1 km from Order 1 <= 3.0 km) & Order 3 (compatible)
        UUID order1 = createPaidReadyOrder(c1Token, rest1Token, rest1Id, 19.8850, 75.3433);
        assertThat(workerService.executeDispatchForOrder(order1, null)).isTrue();
        acceptOnlyOffer(riderToken, riderId, order1);

        UUID order2 = createPaidReadyOrder(c2Token, rest2Token, rest2Id, 19.8950, 75.3433);
        assertThat(workerService.executeDispatchForOrder(order2, null)).isTrue();
        acceptOnlyOffer(riderToken, riderId, order2);

        Rider afterTwo = riderRepository.findById(riderId).orElseThrow();
        assertThat(afterTwo.getCapacity()).isEqualTo(4);
        assertThat(afterTwo.getAssignedOrderCount()).isEqualTo(2);

        // Verify batch-aware ETA reflects 2 active orders and differentiates closer vs farther drop
        Order o1Entity = orderRepository.findWithTrackingAssociationsById(order1).orElseThrow();
        Order o2Entity = orderRepository.findWithTrackingAssociationsById(order2).orElseThrow();
        TrackedOrderState s1 = new TrackedOrderState(
                order1, o1Entity.getStatus(), riderId,
                o1Entity.getRestaurant().getLatitude(), o1Entity.getRestaurant().getLongitude(),
                o1Entity.getDeliveryLatitude(), o1Entity.getDeliveryLongitude(), o1Entity.getAssignedAt()
        );
        TrackedOrderState s2 = new TrackedOrderState(
                order2, o2Entity.getStatus(), riderId,
                o2Entity.getRestaurant().getLatitude(), o2Entity.getRestaurant().getLongitude(),
                o2Entity.getDeliveryLatitude(), o2Entity.getDeliveryLongitude(), o2Entity.getAssignedAt()
        );
        RiderLocationSnapshot loc = new RiderLocationSnapshot(
                riderId, 19.8762, 75.3433, Instant.now(), RiderAvailabilityStatus.AVAILABLE, true
        );
        TrackingEtaDto eta1Batched = etaCalculator.calculateEta(
                s1, trackingService.getActiveSiblingOrderStates(riderId, order1), loc, Instant.now()
        );
        TrackingEtaDto eta2Batched = etaCalculator.calculateEta(
                s2, trackingService.getActiveSiblingOrderStates(riderId, order2), loc, Instant.now()
        );
        assertThat(eta2Batched.distanceKm()).isGreaterThan(eta1Batched.distanceKm());
        assertThat(eta2Batched.minutes()).isGreaterThan(eta1Batched.minutes());

        // 3rd compatible order MUST NOT be offered to rider despite rider capacity=4
        UUID order3 = createPaidReadyOrder(c3Token, rest1Token, rest1Id, 19.8900, 75.3433);
        assertThat(workerService.executeDispatchForOrder(order3, null)).isFalse();
        assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(order3)).isEmpty();

        // Admin cancels Order 1 -> Order 2 stays assigned, capacity drops 2 -> 1, ETA drops to single-order
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);
        mockMvc.perform(post("/api/orders/" + order1 + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\",\"reason\":\"Customer requested cancel\"}"))
                .andExpect(status().isOk());

        assertThat(orderRepository.findById(order1).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orderRepository.findById(order2).orElseThrow().getStatus()).isEqualTo(OrderStatus.READY);
        assertThat(orderRepository.findById(order2).orElseThrow().getAssignedRider().getId()).isEqualTo(riderId);
        assertThat(riderRepository.findById(riderId).orElseThrow().getAssignedOrderCount()).isEqualTo(1);
        assertThat(trackingService.getActiveSiblingOrderStates(riderId, order2)).isEmpty();
    }

    @Test
    void rejectsIncompatibleDeliveryOrderAndRoutesToOtherEligibleRider() throws Exception {
        JsonNode actors = seedActors(2, 1, 2, 2);
        String r1Token = actors.get("riders").get(0).get("token").asText();
        UUID r1Id = UUID.fromString(actors.get("riders").get(0).get("id").asText());
        String r2Token = actors.get("riders").get(1).get("token").asText();
        UUID r2Id = UUID.fromString(actors.get("riders").get(1).get("id").asText());
        String restToken = actors.get("restaurants").get(0).get("token").asText();
        UUID restId = UUID.fromString(actors.get("restaurants").get(0).get("id").asText());
        String c1Token = actors.get("customers").get(0).get("token").asText();
        String c2Token = actors.get("customers").get(1).get("token").asText();

        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8762, 75.3433, restId);
        // Eval seeding places both riders online in Redis; evict Rider 2 so only Rider 1 is initially online.
        redisTemplate.opsForGeo().remove(locationProperties.geoKey(), r2Id.toString());
        redisTemplate.opsForZSet().remove(locationProperties.lastSeenKey(), r2Id.toString());
        redisTemplate.opsForHash().delete(locationProperties.availabilityKey(), r2Id.toString());
        pingRider(r1Token, r1Id, 19.8762, 75.3433);

        UUID order1 = createPaidReadyOrder(c1Token, restToken, restId, 19.8800, 75.3433);
        assertThat(workerService.executeDispatchForOrder(order1, null)).isTrue();
        acceptOnlyOffer(r1Token, r1Id, order1);

        // Delivery 4.5 km away (> 3.0 km) must NOT be offered to Rider 1
        UUID farOrder = createPaidReadyOrder(c2Token, restToken, restId, 19.9210, 75.3433);
        assertThat(workerService.executeDispatchForOrder(farOrder, null)).isFalse();
        assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(farOrder)).isEmpty();

        // Once Rider 2 comes online, farOrder goes to Rider 2
        pingRider(r2Token, r2Id, 19.8765, 75.3433);
        DispatchWorkflow wf = workflowRepository.findByOrderId(farOrder).orElseThrow();
        wf.setStatus(DispatchWorkflowStatus.PENDING);
        wf.setNextRetryAt(null);
        workflowRepository.saveAndFlush(wf);

        assertThat(workerService.executeDispatchForOrder(farOrder, null)).isTrue();
        List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(farOrder);
        assertThat(offers).hasSize(1);
        assertThat(offers.getFirst().getRider().getId()).isEqualTo(r2Id);
    }

    @Test
    void concurrentWorkersDoNotIssueIncompatibleSimultaneousOffersToSameRider() throws Exception {
        JsonNode actors = seedActors(1, 1, 2, 2);
        String riderToken = actors.get("riders").get(0).get("token").asText();
        UUID riderId = UUID.fromString(actors.get("riders").get(0).get("id").asText());
        String restToken = actors.get("restaurants").get(0).get("token").asText();
        UUID restId = UUID.fromString(actors.get("restaurants").get(0).get("id").asText());
        String c1Token = actors.get("customers").get(0).get("token").asText();
        String c2Token = actors.get("customers").get(1).get("token").asText();

        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8762, 75.3433, restId);
        pingRider(riderToken, riderId, 19.8762, 75.3433);

        UUID orderA = createPaidReadyOrder(c1Token, restToken, restId, 19.8800, 75.3433);
        UUID orderB = createPaidReadyOrder(c2Token, restToken, restId, 19.9250, 75.3433);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> f1 = pool.submit(() -> {
                start.await();
                return workerService.executeDispatchForOrder(orderA, null);
            });
            Future<Boolean> f2 = pool.submit(() -> {
                start.await();
                return workerService.executeDispatchForOrder(orderB, null);
            });
            start.countDown();
            boolean r1 = f1.get();
            boolean r2 = f2.get();
            assertThat((r1 ? 1 : 0) + (r2 ? 1 : 0)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        List<DispatchOffer> pendingForRider = offerRepository.findActionableOffersForRider(
                riderId, DispatchOfferStatus.PENDING, Instant.now()
        );
        assertThat(pendingForRider).hasSize(1);
    }

    @Test
    void concurrentDeliveredTransitionsForTwoBatchedOrdersReleaseCapacityToZeroWithoutLostUpdate() throws Exception {
        JsonNode actors = seedActors(1, 1, 2, 2);
        String riderToken = actors.get("riders").get(0).get("token").asText();
        UUID riderId = UUID.fromString(actors.get("riders").get(0).get("id").asText());
        String restToken = actors.get("restaurants").get(0).get("token").asText();
        UUID restId = UUID.fromString(actors.get("restaurants").get(0).get("id").asText());
        String c1Token = actors.get("customers").get(0).get("token").asText();
        String c2Token = actors.get("customers").get(1).get("token").asText();

        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8762, 75.3433, restId);
        pingRider(riderToken, riderId, 19.8762, 75.3433);

        UUID order1 = createPaidReadyOrder(c1Token, restToken, restId, 19.8800, 75.3433);
        assertThat(workerService.executeDispatchForOrder(order1, null)).isTrue();
        acceptOnlyOffer(riderToken, riderId, order1);

        UUID order2 = createPaidReadyOrder(c2Token, restToken, restId, 19.8820, 75.3433);
        assertThat(workerService.executeDispatchForOrder(order2, null)).isTrue();
        acceptOnlyOffer(riderToken, riderId, order2);

        // Both orders picked up; rider assigned_order_count = 2
        for (UUID oid : List.of(order1, order2)) {
            mockMvc.perform(post("/api/orders/" + oid + "/status")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"PICKED_UP\"}"))
                    .andExpect(status().isOk());
        }
        assertThat(riderRepository.findById(riderId).orElseThrow().getAssignedOrderCount()).isEqualTo(2);

        // Concurrent DELIVERED transitions by the same rider must decrement 2 -> 1 -> 0 with zero lost update
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                start.await();
                return mockMvc.perform(post("/api/orders/" + order1 + "/status")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"status\":\"DELIVERED\"}"))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                start.await();
                return mockMvc.perform(post("/api/orders/" + order2 + "/status")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"status\":\"DELIVERED\"}"))
                        .andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(f1.get()).isEqualTo(200);
            assertThat(f2.get()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }

        Rider afterBoth = riderRepository.findById(riderId).orElseThrow();
        assertThat(afterBoth.getAssignedOrderCount()).isEqualTo(0);
        assertThat(afterBoth.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.AVAILABLE);
        assertThat(orderRepository.findById(order1).orElseThrow().isCapacityReleased()).isTrue();
        assertThat(orderRepository.findById(order2).orElseThrow().isCapacityReleased()).isTrue();
    }

    private JsonNode seedActors(int riders, int restaurants, int customers, int capacity) throws Exception {
        String body = """
                {
                  "riders": %d,
                  "restaurants": %d,
                  "customers": %d,
                  "near": {"lat": 19.8762, "lng": 75.3433},
                  "rider_capacity": %d,
                  "namespace": "batchit"
                }
                """.formatted(riders, restaurants, customers, capacity);
        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("data");
    }

    private UUID createPaidReadyOrder(
            String customerToken,
            String restaurantToken,
            UUID restaurantId,
            double deliveryLat,
            double deliveryLng
    ) throws Exception {
        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "delivery_address": "12 MG Road, Aurangabad",
                  "delivery_latitude": %s,
                  "delivery_longitude": %s,
                  "items": [{"item_name": "Thali", "quantity": 1, "unit_price": 300.00}]
                }
                """.formatted(restaurantId, deliveryLat, deliveryLng);
        MvcResult created = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", "batch-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andReturn();
        UUID orderId = UUID.fromString(
                objectMapper.readTree(created.getResponse().getContentAsString()).get("data").get("id").asText()
        );

        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"" + orderId + "\"}"))
                .andExpect(status().isCreated());

        String webhookBody = """
                {
                  "id": "evt_%s",
                  "type": "payment.succeeded",
                  "data": {
                    "order_id": "%s",
                    "amount": 300.00
                  }
                }
                """.formatted(UUID.randomUUID(), orderId);
        long ts = Instant.now().getEpochSecond();
        String sig = "t=" + ts + ",v1=" + hmacSha256(TEST_WEBHOOK_SECRET, ts + "." + webhookBody);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookBody))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk());
        // Prevent background pollers from earlier cached IT contexts from claiming this deterministic test order.
        jdbcTemplate.update(
                "UPDATE dispatch_outbox_events SET status = 'PROCESSED', processed_at = NOW() WHERE order_id = ?",
                orderId
        );
        return orderId;
    }

    private void acceptOnlyOffer(String riderToken, UUID riderId, UUID orderId) throws Exception {
        MvcResult list = mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode offers = objectMapper.readTree(list.getResponse().getContentAsString()).get("data").get("offers");
        String offerId = null;
        for (JsonNode n : offers) {
            if (orderId.toString().equals(n.get("order_id").asText())) {
                offerId = n.get("offer_id").asText();
            }
        }
        assertThat(offerId).isNotNull();
        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken))
                .andExpect(status().isOk());
    }

    private void pingRider(String riderToken, UUID riderId, double lat, double lng) throws Exception {
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":" + lat + ",\"lng\":" + lng + ",\"accuracy\":5.0}"))
                .andExpect(status().isOk());
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("data").get("accessToken").asText();
    }

    private static String hmacSha256(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }
}
