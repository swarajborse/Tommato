package com.tomato.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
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
import com.tomato.support.BasePostgresIT;
import com.tomato.tracking.service.TrackingRouter;
import com.tomato.user.repository.UserRepository;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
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

class OrderTrackingLifecycleAndReconnectIT extends BasePostgresIT {

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private TrackingRouter trackingRouter;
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
    private PaymentWebhookAttemptRepository paymentWebhookAttemptRepository;
    @Autowired
    private PaymentWebhookEventRepository paymentWebhookEventRepository;
    @Autowired
    private PaymentRepository paymentRepository;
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
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldStreamEndToEndOrderLifecycleLocationsEtaUpdatesReconnectAndTerminalDelivery() throws Exception {
        String custToken = registerAndLogin("Live Cust", "sse-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("Live Rest", "sse-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "Live Kitchen", "address", "Center", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = restaurantRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("sse-rest@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        String riderToken = registerAndLogin("Live Rider", "sse-rider@test.com", "RIDER", Map.of("capacity", 2));
        UUID riderId = riderRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("sse-rider@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        // Rider online ~2.5 km south of restaurant
        pingLocation(riderId, riderToken, 19.8537, 75.3433);

        // Delivery 5 km north of restaurant
        UUID orderId = createOrder(custToken, restId, "sse-lc-1", 19.9212, 75.3433);

        try (SseRecorder primaryStream = openSseStream(orderId, custToken, null);
             SseRecorder siblingStream = openSseStream(orderId, custToken, null)) {

            // 1. Initial snapshot delivered to both subscribers
            SseFrame snap = primaryStream.awaitEvent(f -> "snapshot".equals(f.event()));
            assertThat(snap.data().path("order_status").asText()).isEqualTo("PLACED");
            assertThat(snap.data().path("eta").path("available").asBoolean()).isFalse();

            // 2. Pay & move ACCEPTED -> READY (live order_status events delivered after commit)
            payOrder(orderId, custToken, new BigDecimal("250.00"));
            postOrderStatus(orderId, restToken, "ACCEPTED", "Paid");
            postOrderStatus(orderId, restToken, "READY", "Ready");

            primaryStream.awaitEvent(f -> "order_status".equals(f.event())
                    && "ACCEPTED".equals(f.data().path("status").asText()));
            primaryStream.awaitEvent(f -> "order_status".equals(f.event())
                    && "READY".equals(f.data().path("status").asText()));

            // 3. Wait for async offer, rider accepts -> rider_assigned + eta_update emitted
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1)
            );
            DispatchOffer offer = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst();
            postJson("/api/riders/" + riderId + "/offers/" + offer.getId() + "/accept", "{}", riderToken);

            SseFrame assignedFrame = primaryStream.awaitEvent(f -> "rider_assigned".equals(f.event()));
            assertThat(assignedFrame.data().path("rider_id").asText()).isEqualTo(riderId.toString());

            SseFrame initialEta = primaryStream.awaitEvent(f -> "eta_update".equals(f.event()));
            assertThat(initialEta.data().path("available").asBoolean()).isTrue();
            int prePickupEtaMinutes = initialEta.data().path("eta_minutes").asInt();
            assertThat(prePickupEtaMinutes).isPositive();

            // 4. Live rider location ping closer to restaurant recalculates pre-pickup ETA
            pingLocation(riderId, riderToken, 19.8740, 75.3433);
            SseFrame locFrame1 = primaryStream.awaitEvent(f -> "rider_location".equals(f.event())
                    && Math.abs(f.data().path("lat").asDouble() - 19.8740) < 0.0002);
            assertThat(locFrame1.data().path("rider_id").asText()).isEqualTo(riderId.toString());

            long loc1Seq = locFrame1.data().path("sequence").asLong();
            SseFrame etaAfterMove1 = primaryStream.awaitEvent(f -> "eta_update".equals(f.event())
                    && f.data().path("sequence").asLong() > loc1Seq);
            assertThat(etaAfterMove1.data().path("eta_minutes").asInt()).isLessThan(prePickupEtaMinutes);

            // 5. Disconnect sibling stream & reconnect primary with Last-Event-ID -> sibling disconnect must not break primary
            siblingStream.close();
            long reconnectFloorSeq = etaAfterMove1.data().path("sequence").asLong();
            String lastEventId = etaAfterMove1.id();

            postOrderStatus(orderId, riderToken, "PICKED_UP", "Picked up");
            primaryStream.awaitEvent(f -> "order_status".equals(f.event())
                    && "PICKED_UP".equals(f.data().path("status").asText()));

            try (SseRecorder reconnectedStream = openSseStream(orderId, custToken, lastEventId)) {
                SseFrame reconnectSnap = reconnectedStream.awaitEvent(f -> "snapshot".equals(f.event()));
                assertThat(reconnectSnap.data().path("order_status").asText()).isEqualTo("PICKED_UP");
                assertThat(reconnectSnap.data().path("sequence").asLong()).isGreaterThan(reconnectFloorSeq);
                assertThat(reconnectSnap.data().path("recovery_mode").asText()).isEqualTo("LATEST_SNAPSHOT");

                // Post-pickup location ping pushes smaller ETA directly to destination
                pingLocation(riderId, riderToken, 19.9000, 75.3433);
                reconnectedStream.awaitEvent(f -> "rider_location".equals(f.event())
                        && Math.abs(f.data().path("lat").asDouble() - 19.9000) < 0.0002);
                reconnectedStream.awaitEvent(f -> "eta_update".equals(f.event())
                        && f.data().path("distance_km").asDouble() < 3.0);

                // 6. Terminal DELIVERED emits order_status + order_delivered and closes SSE streams
                postOrderStatus(orderId, riderToken, "DELIVERED", "Delivered");
                reconnectedStream.awaitEvent(f -> "order_delivered".equals(f.event()));
                primaryStream.awaitEvent(f -> "order_delivered".equals(f.event()));
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                    assertThat(reconnectedStream.isClosedCleanly()).isTrue();
                    assertThat(primaryStream.isClosedCleanly()).isTrue();
                });
            }
        }
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(trackingRouter.getOrderSubscriberCount(orderId)).isZero()
        );
    }

    @Test
    void shouldDeliverOrderCancelledTerminalEventAndCloseSseStream() throws Exception {
        String custToken = registerAndLogin("Cancel Cust", "sse-cancel@test.com", "CUSTOMER", Map.of());
        registerAndLogin("Cancel Rest", "sse-cancel-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "Cancel Cafe", "address", "Center", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = restaurantRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("sse-cancel-rest@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        UUID orderId = createOrder(custToken, restId, "sse-cancel-1", 19.88, 75.35);

        try (SseRecorder stream = openSseStream(orderId, custToken, null)) {
            stream.awaitEvent(f -> "snapshot".equals(f.event()));
            postOrderStatus(orderId, custToken, "CANCELLED", "Changed mind");
            SseFrame cancelled = stream.awaitEvent(f -> "order_cancelled".equals(f.event()));
            assertThat(cancelled.data().path("status").asText()).isEqualTo("CANCELLED");
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    assertThat(stream.isClosedCleanly()).isTrue()
            );
        }
    }

    private SseRecorder openSseStream(UUID orderId, String token, String lastEventId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/track"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET();
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        HttpResponse<java.io.InputStream> response = httpClient.send(
                builder.build(), HttpResponse.BodyHandlers.ofInputStream()
        );
        assertThat(response.statusCode()).isEqualTo(200);
        return new SseRecorder(response.body(), objectMapper);
    }

    private UUID createOrder(String customerToken, UUID restaurantId, String key, double delivLat, double delivLng)
            throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "restaurant_id", restaurantId.toString(),
                "items", List.of(Map.of("item_name", "Thali", "quantity", 1, "unit_price", new BigDecimal("250.00"))),
                "delivery_address", "10 Tracking Road",
                "delivery_latitude", delivLat,
                "delivery_longitude", delivLng
        ));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(201);
        return UUID.fromString(objectMapper.readTree(res.body()).path("data").path("id").asText());
    }

    private void payOrder(UUID orderId, String custToken, BigDecimal amount) throws Exception {
        postJson("/api/payments/initiate", "{\"order_id\": \"" + orderId + "\"}", custToken, 201);
        String hookBody = objectMapper.writeValueAsString(Map.of(
                "id", "evt_" + orderId,
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId.toString(), "amount", amount)
        ));
        long ts = Instant.now().getEpochSecond();
        String sig = "t=" + ts + ",v1=" + hmacSha256Hex(TEST_WEBHOOK_SECRET, ts + "." + hookBody);
        HttpRequest hookReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/payments/webhook"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header("X-Signature", sig)
                .POST(HttpRequest.BodyPublishers.ofString(hookBody))
                .build();
        assertThat(httpClient.send(hookReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    private void postOrderStatus(UUID orderId, String token, String status, String reason) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("status", status, "reason", reason));
        postJson("/api/orders/" + orderId + "/status", body, token, 200);
    }

    private void pingLocation(UUID riderId, String riderToken, double lat, double lng) throws Exception {
        postJson("/api/riders/" + riderId + "/location",
                "{\"lat\": " + lat + ", \"lng\": " + lng + ", \"accuracy\": 5.0}", riderToken, 200);
    }

    private void postJson(String path, String json, String token) throws Exception {
        postJson(path, json, token, 200);
    }

    private void postJson(String path, String json, String token, int expectedStatus) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(expectedStatus);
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

        HttpRequest regReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/auth/register"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();
        assertThat(httpClient.send(regReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(201);

        HttpRequest loginReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/auth/login"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                        "email", email,
                        "password", "StrongPassword123"
                ))))
                .build();
        HttpResponse<String> res = httpClient.send(loginReq, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        return objectMapper.readTree(res.body()).path("data").path("accessToken").asText();
    }

    private String hmacSha256Hex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private record SseFrame(String id, String event, JsonNode data) {
    }

    private static final class SseRecorder implements AutoCloseable {
        private final java.io.InputStream inputStream;
        private final CopyOnWriteArrayList<SseFrame> frames = new CopyOnWriteArrayList<>();
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final Thread readerThread;

        private SseRecorder(java.io.InputStream inputStream, ObjectMapper mapper) {
            this.inputStream = inputStream;
            this.readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
                    String id = null;
                    String event = null;
                    StringBuilder data = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("id:")) {
                            id = line.substring(3).trim();
                        } else if (line.startsWith("event:")) {
                            event = line.substring(6).trim();
                        } else if (line.startsWith("data:")) {
                            data.append(line.substring(5).trim());
                        } else if (line.isBlank() && data.length() > 0) {
                            JsonNode node = mapper.readTree(data.toString());
                            frames.add(new SseFrame(id, event, node));
                            id = null;
                            event = null;
                            data.setLength(0);
                        }
                    }
                } catch (Exception ignored) {
                    // Expected when stream closes client-side
                } finally {
                    closed.set(true);
                }
            }, "sse-test-reader");
            this.readerThread.setDaemon(true);
            this.readerThread.start();
        }

        private SseFrame awaitEvent(java.util.function.Predicate<SseFrame> predicate) {
            await().atMost(Duration.ofSeconds(10)).until(() -> frames.stream().anyMatch(predicate));
            return frames.stream().filter(predicate).findFirst().orElseThrow();
        }

        private boolean isClosedCleanly() {
            return closed.get();
        }

        @Override
        public void close() {
            try {
                inputStream.close();
            } catch (Exception ignored) {
            }
            readerThread.interrupt();
        }
    }
}
