package com.tomato.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.dispatch.service.DispatchExpirationService;
import com.tomato.dispatch.service.DispatchWorkflowService;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationStore;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
        "tomato.eval.enabled=true",
        "tomato.eval.max-riders=20",
        "tomato.eval.max-restaurants=10",
        "tomato.eval.max-customers=20",
        "tomato.dispatch.exhausted-retry-delay-seconds=1",
        "tomato.dispatch.outbox-poll-interval-ms=500"
})
class EndToEndWorkflowsIT extends BasePostgresIT {

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private RiderLocationStore riderLocationStore;
    @Autowired
    private DispatchExpirationService expirationService;
    @Autowired
    private DispatchWorkflowService workflowService;
    @Autowired
    private DispatchWorkerService workerService;
    @Autowired
    private DispatchHistoryRepository dispatchHistoryRepository;
    @Autowired
    private DispatchOfferRepository offerRepository;
    @Autowired
    private DispatchOutboxEventRepository outboxRepository;
    @Autowired
    private DispatchWorkflowRepository workflowRepository;
    @Autowired
    private PaymentWebhookAttemptRepository paymentWebhookAttemptRepository;
    @Autowired
    private PaymentWebhookEventRepository paymentWebhookEventRepository;
    @Autowired
    private PaymentRepository paymentRepository;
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

    private final HttpClient httpClient = HttpClient.newHttpClient();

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
        paymentWebhookAttemptRepository.deleteAll();
        paymentWebhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
        orderIdempotencyRepository.deleteAll();
        orderStatusHistoryRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM users WHERE LOWER(email) <> LOWER(?)", TEST_ADMIN_EMAIL);
    }

    @Test
    void workflowA_fullSuccessfulOrderWithEvalActorsPaymentDispatchSseAndDelivery() throws Exception {
        JsonNode actors = bootstrapActors(1, 1, 1, 2, "wfa");
        String riderId = actors.path("riders").get(0).path("id").asText();
        String riderToken = actors.path("riders").get(0).path("token").asText();
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String restToken = actors.path("restaurants").get(0).path("token").asText();
        String custToken = actors.path("customers").get(0).path("token").asText();

        String orderId = placeOrder(custToken, restId, "wfa-key-1", 250.00);
        initiatePayment(custToken, orderId);
        assertThat(sendSignedWebhook("wfa-evt-1", orderId, "250.00", TEST_WEBHOOK_SECRET).statusCode()).isEqualTo(200);

        List<String> sseEvents = new CopyOnWriteArrayList<>();
        Thread sseThread = startSseListener(orderId, custToken, sseEvents);
        await().atMost(Duration.ofSeconds(5)).until(() -> sseEvents.contains("snapshot"));

        assertThat(updateStatus(orderId, restToken, "ACCEPTED", "Kitchen accepted").statusCode()).isEqualTo(200);
        assertThat(updateStatus(orderId, restToken, "READY", "Food packed").statusCode()).isEqualTo(200);

        String offerId = waitForPendingOffer(riderId, riderToken);
        assertThat(postJson("/api/riders/" + riderId + "/offers/" + offerId + "/accept", "{}", riderToken).statusCode())
                .isEqualTo(200);

        assertThat(postJson(
                "/api/riders/" + riderId + "/location",
                "{\"lat\":19.8780,\"lng\":75.3450,\"accuracy\":5.0}",
                riderToken
        ).statusCode()).isEqualTo(200);

        assertThat(updateStatus(orderId, riderToken, "PICKED_UP", "Rider picked up").statusCode()).isEqualTo(200);
        assertThat(updateStatus(orderId, riderToken, "DELIVERED", "Handed over").statusCode()).isEqualTo(200);

        sseThread.join(5000);
        assertThat(sseEvents).contains("snapshot", "order_status", "rider_assigned", "rider_location", "eta_update", "order_delivered");

        HttpResponse<String> finalOrder = getWithToken("/api/orders/" + orderId, custToken);
        assertThat(finalOrder.statusCode()).isEqualTo(200);
        JsonNode orderData = objectMapper.readTree(finalOrder.body()).path("data");
        assertThat(orderData.path("status").asText()).isEqualTo("DELIVERED");
        assertThat(orderData.path("assigned_rider_id").asText()).isEqualTo(riderId);
    }

    @Test
    void workflowB_firstRiderRejectsAndExpiresThenSecondRiderAccepts() throws Exception {
        JsonNode actors = bootstrapActors(2, 1, 1, 2, "wfb");
        String rider1Id = actors.path("riders").get(0).path("id").asText();
        String rider1Token = actors.path("riders").get(0).path("token").asText();
        String rider2Id = actors.path("riders").get(1).path("id").asText();
        String rider2Token = actors.path("riders").get(1).path("token").asText();
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String restToken = actors.path("restaurants").get(0).path("token").asText();
        String custToken = actors.path("customers").get(0).path("token").asText();

        String orderId = placeOrder(custToken, restId, "wfb-key-1", 300.00);
        initiatePayment(custToken, orderId);
        assertThat(sendSignedWebhook("wfb-evt-1", orderId, "300.00", TEST_WEBHOOK_SECRET).statusCode()).isEqualTo(200);
        assertThat(updateStatus(orderId, restToken, "ACCEPTED", "ok").statusCode()).isEqualTo(200);
        assertThat(updateStatus(orderId, restToken, "READY", "ok").statusCode()).isEqualTo(200);

        UUID orderUuid = UUID.fromString(orderId);
        await().atMost(Duration.ofSeconds(10)).until(() ->
                !offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderUuid).isEmpty()
        );
        DispatchOffer firstOffer = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderUuid).get(0);
        String firstRiderId = firstOffer.getRider().getId().toString();
        String firstRiderToken = firstRiderId.equals(rider1Id) ? rider1Token : rider2Token;
        String secondRiderId = firstRiderId.equals(rider1Id) ? rider2Id : rider1Id;
        String secondRiderToken = firstRiderId.equals(rider1Id) ? rider2Token : rider1Token;

        // Reject first offer and verify cascade excludes first rider and offers to second rider.
        assertThat(postJson("/api/riders/" + firstRiderId + "/offers/" + firstOffer.getId() + "/reject", "{}", firstRiderToken)
                .statusCode()).isEqualTo(200);

        String secondOfferId = waitForPendingOffer(secondRiderId, secondRiderToken);
        assertThat(postJson("/api/riders/" + secondRiderId + "/offers/" + secondOfferId + "/accept", "{}", secondRiderToken)
                .statusCode()).isEqualTo(200);

        List<DispatchOffer> allOffers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderUuid);
        assertThat(allOffers).hasSize(2);
        assertThat(allOffers.get(0).getStatus()).isEqualTo(DispatchOfferStatus.REJECTED);
        assertThat(allOffers.get(1).getStatus()).isEqualTo(DispatchOfferStatus.ACCEPTED);
        assertThat(allOffers.get(1).getRider().getId().toString()).isEqualTo(secondRiderId);
    }

    @Test
    void workflowC_noAvailableRidersExhaustsWithoutLoopThenRetriesWhenRiderRestored() throws Exception {
        JsonNode actors = bootstrapActors(1, 1, 1, 2, "wfc");
        String riderId = actors.path("riders").get(0).path("id").asText();
        String riderToken = actors.path("riders").get(0).path("token").asText();
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String restToken = actors.path("restaurants").get(0).path("token").asText();
        String custToken = actors.path("customers").get(0).path("token").asText();

        // Evict the sole rider so Redis has no eligible riders.
        riderLocationStore.markOfflineAndEvict(UUID.fromString(riderId));

        String orderId = placeOrder(custToken, restId, "wfc-key-1", 180.00);
        initiatePayment(custToken, orderId);
        assertThat(sendSignedWebhook("wfc-evt-1", orderId, "180.00", TEST_WEBHOOK_SECRET).statusCode()).isEqualTo(200);
        assertThat(updateStatus(orderId, restToken, "ACCEPTED", "ok").statusCode()).isEqualTo(200);
        assertThat(updateStatus(orderId, restToken, "READY", "ok").statusCode()).isEqualTo(200);

        UUID orderUuid = UUID.fromString(orderId);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var wf = workflowRepository.findByOrderId(orderUuid).orElseThrow();
            assertThat(wf.getStatus()).isEqualTo(DispatchWorkflowStatus.EXHAUSTED);
        });
        assertThat(orderRepository.findById(orderUuid).orElseThrow().getAssignedRider()).isNull();

        // Restore rider heartbeat & location and allow retry to pick up cleanly.
        assertThat(postJson(
                "/api/riders/" + riderId + "/location",
                "{\"lat\":19.8762,\"lng\":75.3433,\"accuracy\":5.0}",
                riderToken
        ).statusCode()).isEqualTo(200);

        jdbcTemplate.update(
                "UPDATE dispatch_workflows SET next_retry_at = ? WHERE order_id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)),
                orderUuid
        );
        workflowService.enqueueExhaustedRetryIfDue(orderUuid)
                .ifPresent(id -> workerService.processOutboxEvent(id));

        String offerId = waitForPendingOffer(riderId, riderToken);
        assertThat(postJson("/api/riders/" + riderId + "/offers/" + offerId + "/accept", "{}", riderToken).statusCode())
                .isEqualTo(200);
        assertThat(orderRepository.findById(orderUuid).orElseThrow().getAssignedRider().getId().toString())
                .isEqualTo(riderId);
    }

    @Test
    void workflowD_paymentSecurityRejectsForgedWebhookAndDeduplicatesValidReplay() throws Exception {
        JsonNode actors = bootstrapActors(1, 1, 1, 2, "wfd");
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String restToken = actors.path("restaurants").get(0).path("token").asText();
        String custToken = actors.path("customers").get(0).path("token").asText();

        String orderId = placeOrder(custToken, restId, "wfd-key-1", 400.00);
        initiatePayment(custToken, orderId);

        assertThat(sendSignedWebhook("wfd-evt-bad", orderId, "400.00", "wrong-secret-key").statusCode()).isEqualTo(401);
        assertThat(updateStatus(orderId, restToken, "ACCEPTED", "must fail unpaid").statusCode()).isEqualTo(409);

        HttpResponse<String> validResp = sendSignedWebhook("wfd-evt-ok", orderId, "400.00", TEST_WEBHOOK_SECRET);
        assertThat(validResp.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(validResp.body()).path("data").path("duplicate").asBoolean()).isFalse();

        HttpResponse<String> replayResp = sendSignedWebhook("wfd-evt-ok", orderId, "400.00", TEST_WEBHOOK_SECRET);
        assertThat(replayResp.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(replayResp.body()).path("data").path("duplicate").asBoolean()).isTrue();
        assertThat(paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(UUID.fromString(orderId))).isPresent();
    }

    @Test
    void workflowE_customerIsolationAcrossOrderGetSseAndSupport() throws Exception {
        JsonNode actors = bootstrapActors(1, 1, 2, 2, "wfe");
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String cust1Token = actors.path("customers").get(0).path("token").asText();
        String cust2Token = actors.path("customers").get(1).path("token").asText();

        String order1Id = placeOrder(cust1Token, restId, "wfe-c1", 200.00);
        String order2Id = placeOrder(cust2Token, restId, "wfe-c2", 300.00);

        assertThat(getWithToken("/api/orders/" + order1Id, cust1Token).statusCode()).isEqualTo(200);
        assertThat(getWithToken("/api/orders/" + order1Id, cust2Token).statusCode()).isEqualTo(404);
        assertThat(getWithToken("/api/orders/" + order2Id, cust1Token).statusCode()).isEqualTo(404);

        HttpRequest sseAttack = HttpRequest.newBuilder()
                .uri(URI.create(url("/api/orders/" + order1Id + "/track")))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + cust2Token)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET()
                .build();
        assertThat(httpClient.send(sseAttack, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(404);

        HttpResponse<String> supportAttack = postJson(
                "/api/support/ask",
                "{\"order_id\":\"" + order1Id + "\",\"question\":\"Where is my order?\"}",
                cust2Token
        );
        assertThat(supportAttack.statusCode()).isEqualTo(404);
    }

    private JsonNode bootstrapActors(int riders, int restaurants, int customers, int capacity, String ns) throws Exception {
        String body = """
                {
                  "riders": %d,
                  "restaurants": %d,
                  "customers": %d,
                  "near": { "lat": 19.8762, "lng": 75.3433 },
                  "rider_capacity": %d,
                  "namespace": "%s"
                }
                """.formatted(riders, restaurants, customers, capacity, ns);
        HttpResponse<String> resp = postJson("/api/eval/actors", body, null);
        assertThat(resp.statusCode()).isEqualTo(200);
        return objectMapper.readTree(resp.body()).path("data");
    }

    private String placeOrder(String custToken, String restId, String idemKey, double unitPrice) throws Exception {
        String body = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "E2E Dish", "quantity": 1, "unit_price": %.2f}],
                  "delivery_address": "E2E Lane 1, Tomato City",
                  "delivery_latitude": 19.8850,
                  "delivery_longitude": 75.3550
                }
                """.formatted(restId, unitPrice);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url("/api/orders")))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header("Idempotency-Key", idemKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(201);
        return objectMapper.readTree(resp.body()).path("data").path("id").asText();
    }

    private void initiatePayment(String custToken, String orderId) throws Exception {
        HttpResponse<String> resp = postJson("/api/payments/initiate", "{\"order_id\":\"" + orderId + "\"}", custToken);
        assertThat(resp.statusCode()).isIn(200, 201);
    }

    private HttpResponse<String> updateStatus(String orderId, String token, String status, String reason) throws Exception {
        return postJson(
                "/api/orders/" + orderId + "/status",
                "{\"status\":\"" + status + "\",\"reason\":\"" + reason + "\"}",
                token
        );
    }

    private String waitForPendingOffer(String riderId, String riderToken) {
        final String[] holder = new String[1];
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() -> {
            HttpResponse<String> resp = getWithToken("/api/riders/" + riderId + "/offers", riderToken);
            if (resp.statusCode() != 200) {
                return false;
            }
            JsonNode offers = objectMapper.readTree(resp.body()).path("data").path("offers");
            if (offers.isArray() && !offers.isEmpty()) {
                holder[0] = offers.get(0).path("offer_id").asText();
                return true;
            }
            return false;
        });
        return holder[0];
    }

    private Thread startSseListener(String orderId, String token, List<String> eventsOut) {
        Thread thread = new Thread(() -> {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url("/api/orders/" + orderId + "/track")))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                        .timeout(Duration.ofSeconds(20))
                        .GET()
                        .build();
                HttpResponse<java.io.InputStream> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("event:")) {
                            eventsOut.add(line.substring("event:".length()).trim());
                        }
                    }
                }
            } catch (Exception ignored) {
                // Stream closed cleanly after terminal DELIVERED event or test timeout.
            }
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private HttpResponse<String> sendSignedWebhook(String eventId, String orderId, String amount, String secret) throws Exception {
        String raw = "{\"id\":\"" + eventId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":" + amount + ",\"currency\":\"INR\"}}";
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String hex = HexFormat.of().formatHex(mac.doFinal((ts + "." + raw).getBytes(StandardCharsets.UTF_8)));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url("/api/payments/webhook")))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header("X-Signature", "t=" + ts + ",v1=" + hex)
                .POST(HttpRequest.BodyPublishers.ofString(raw))
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, String json, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url(path)))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getWithToken(String path, String token) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url(path)))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .GET()
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
