package com.tomato.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.order.repository.OrderRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.support.BasePostgresIT;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "tomato.eval.enabled=true",
        "tomato.dispatch.worker-enabled=false",
        "tomato.dispatch.search-radius-km=2.0",
        "tomato.dispatch.surge.enabled=true",
        "tomato.dispatch.surge.demand-supply-threshold=1.5",
        "tomato.dispatch.surge.max-radius-multiplier=1.5",
        "tomato.dispatch.surge.load-balance-penalty-km-per-assigned-order=0.75"
})
class DispatchSurgeAssignmentIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private DispatchWorkerService workerService;
    @Autowired
    private DispatchOfferRepository offerRepository;
    @Autowired
    private OrderRepository orderRepository;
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
    void expandsSearchRadiusDuringDemandSurgeWithoutChangingCustomerPricing() throws Exception {
        JsonNode actors = seedActors(1, 1, 2, 2);
        String riderToken = actors.get("riders").get(0).get("token").asText();
        UUID riderId = UUID.fromString(actors.get("riders").get(0).get("id").asText());
        String restToken = actors.get("restaurants").get(0).get("token").asText();
        UUID restId = UUID.fromString(actors.get("restaurants").get(0).get("id").asText());
        String c1Token = actors.get("customers").get(0).get("token").asText();
        String c2Token = actors.get("customers").get(1).get("token").asText();

        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8762, 75.3433, restId);
        // ~2.55 km north -> outside base 2.0 km radius, inside expanded 3.0 km surge radius
        pingRider(riderToken, riderId, 19.8992, 75.3433);

        UUID order1 = createPaidReadyOrder(c1Token, restToken, restId, 19.8820, 75.3433);
        createPaidReadyOrder(c2Token, restToken, restId, 19.8840, 75.3433);

        assertThat(workerService.executeDispatchForOrder(order1, null)).isTrue();
        List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(order1);
        assertThat(offers).hasSize(1);
        assertThat(offers.getFirst().getRider().getId()).isEqualTo(riderId);

        // Customer order total must remain unchanged (no surge pricing)
        assertThat(orderRepository.findById(order1).orElseThrow().getTotal())
                .isEqualByComparingTo(new BigDecimal("300.00"));
    }

    @Test
    void favorsIdleRiderOverCloserLoadedRiderDuringSurge() throws Exception {
        JsonNode actors = seedActors(2, 1, 4, 2);
        String loadedToken = actors.get("riders").get(0).get("token").asText();
        UUID loadedId = UUID.fromString(actors.get("riders").get(0).get("id").asText());
        String idleToken = actors.get("riders").get(1).get("token").asText();
        UUID idleId = UUID.fromString(actors.get("riders").get(1).get("id").asText());
        String restToken = actors.get("restaurants").get(0).get("token").asText();
        UUID restId = UUID.fromString(actors.get("restaurants").get(0).get("id").asText());

        jdbcTemplate.update("UPDATE restaurants SET latitude = ?, longitude = ? WHERE id = ?", 19.8762, 75.3433, restId);
        // Evict idle rider temporarily so loaded rider takes order #1
        redisTemplate.opsForGeo().remove(locationProperties.geoKey(), idleId.toString());
        redisTemplate.opsForZSet().remove(locationProperties.lastSeenKey(), idleId.toString());
        redisTemplate.opsForHash().delete(locationProperties.availabilityKey(), idleId.toString());
        pingRider(loadedToken, loadedId, 19.8798, 75.3433); // ~0.40 km north

        UUID seedOrder = createPaidReadyOrder(
                actors.get("customers").get(0).get("token").asText(), restToken, restId, 19.8820, 75.3433
        );
        assertThat(workerService.executeDispatchForOrder(seedOrder, null)).isTrue();
        acceptOfferForOrder(loadedToken, loadedId, seedOrder);

        // Bring idle rider online at ~0.90 km north (score 0.90 < loaded 0.40 + 0.75 = 1.15)
        pingRider(idleToken, idleId, 19.8843, 75.3433);

        // Seed 3 unassigned READY orders -> ratio 3/2 = 1.5 >= 1.5 threshold
        UUID targetOrder = createPaidReadyOrder(
                actors.get("customers").get(1).get("token").asText(), restToken, restId, 19.8850, 75.3433
        );
        createPaidReadyOrder(
                actors.get("customers").get(2).get("token").asText(), restToken, restId, 19.8860, 75.3433
        );
        createPaidReadyOrder(
                actors.get("customers").get(3).get("token").asText(), restToken, restId, 19.8870, 75.3433
        );

        assertThat(workerService.executeDispatchForOrder(targetOrder, null)).isTrue();
        List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(targetOrder);
        assertThat(offers).hasSize(1);
        assertThat(offers.getFirst().getRider().getId()).isEqualTo(idleId);
    }

    private JsonNode seedActors(int riders, int restaurants, int customers, int capacity) throws Exception {
        String body = """
                {
                  "riders": %d,
                  "restaurants": %d,
                  "customers": %d,
                  "near": {"lat": 19.8762, "lng": 75.3433},
                  "rider_capacity": %d,
                  "namespace": "surgeit"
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
                        .header("Idempotency-Key", "surge-" + UUID.randomUUID())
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
        // Prevent background pollers from earlier cached IT contexts (where surge=false) from claiming this test order.
        jdbcTemplate.update(
                "UPDATE dispatch_outbox_events SET status = 'PROCESSED', processed_at = NOW() WHERE order_id = ?",
                orderId
        );
        return orderId;
    }

    private void acceptOfferForOrder(String riderToken, UUID riderId, UUID orderId) throws Exception {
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

    private static String hmacSha256(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }
}
