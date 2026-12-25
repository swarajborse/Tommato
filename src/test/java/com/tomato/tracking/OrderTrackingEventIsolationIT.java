package com.tomato.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.event.OrderStatusChangedEvent;
import com.tomato.customer.repository.CustomerRepository;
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
import com.tomato.support.BasePostgresIT;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

class OrderTrackingEventIsolationIT extends BasePostgresIT {

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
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
    void shouldNotEmitSseEventsOnRolledBackTransactionsAndShouldIsolateMultiOrderRiderUpdates() throws Exception {
        String custAToken = registerAndLogin("Cust A", "iso-ca@test.com", "CUSTOMER", Map.of());
        String custBToken = registerAndLogin("Cust B", "iso-cb@test.com", "CUSTOMER", Map.of());
        registerAndLogin("Iso Rest", "iso-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "Iso Hub", "address", "Center", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = restaurantRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("iso-rest@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        String riderToken = registerAndLogin("Shared Rider", "iso-rider@test.com", "RIDER", Map.of("capacity", 2));
        UUID riderId = riderRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("iso-rider@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        // Order A is PICKED_UP to North dest (19.9212, 75.3433); Order B is READY to South dest (19.8300, 75.3433)
        UUID orderAId = createOrder(custAToken, restId, "iso-a", 19.9212, 75.3433);
        UUID orderBId = createOrder(custBToken, restId, "iso-b", 19.8300, 75.3433);

        Rider sharedRider = riderRepository.findById(riderId).orElseThrow();
        Order orderA = orderRepository.findById(orderAId).orElseThrow();
        orderA.setAssignedRider(sharedRider);
        orderA.setAssignedAt(Instant.now());
        orderA.setStatus(OrderStatus.PICKED_UP);
        orderRepository.saveAndFlush(orderA);

        Order orderB = orderRepository.findById(orderBId).orElseThrow();
        orderB.setAssignedRider(sharedRider);
        orderB.setAssignedAt(Instant.now());
        orderB.setStatus(OrderStatus.READY);
        orderRepository.saveAndFlush(orderB);

        try (StreamRecorder streamA = openSseStream(orderAId, custAToken);
             StreamRecorder streamB = openSseStream(orderBId, custBToken)) {

            streamA.awaitEvent("snapshot");
            streamB.awaitEvent("snapshot");

            // 1. Publish OrderStatusChangedEvent inside a transaction that rolls back -> ZERO SSE event delivered
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    eventPublisher.publishEvent(new OrderStatusChangedEvent(
                            orderAId,
                            OrderStatus.PICKED_UP,
                            OrderStatus.DELIVERED,
                            riderId,
                            19.8762,
                            75.3433,
                            19.9212,
                            75.3433,
                            "Should roll back",
                            Instant.now()
                    ));
                    throw new IllegalStateException("Forced rollback");
                });
            } catch (IllegalStateException expected) {
                // Intended rollback
            }

            // 2. Rider sends live location ping -> each stream receives ONLY its own order_id and order-specific ETA
            HttpRequest locReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/api/riders/" + riderId + "/location"))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"lat\": 19.8900, \"lng\": 75.3433, \"accuracy\": 4.0}"))
                    .build();
            assertThat(httpClient.send(locReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);

            SseFrame locA = streamA.awaitEvent("rider_location");
            SseFrame etaA = streamA.awaitEvent("eta_update");
            SseFrame locB = streamB.awaitEvent("rider_location");
            SseFrame etaB = streamB.awaitEvent("eta_update");

            assertThat(locA.data().path("order_id").asText()).isEqualTo(orderAId.toString());
            assertThat(etaA.data().path("order_id").asText()).isEqualTo(orderAId.toString());
            assertThat(locB.data().path("order_id").asText()).isEqualTo(orderBId.toString());
            assertThat(etaB.data().path("order_id").asText()).isEqualTo(orderBId.toString());

            // Strictly verify neither rolled-back DELIVERED event nor cross-customer order IDs leaked
            assertThat(streamA.allFrames()).noneMatch(f -> "order_delivered".equals(f.event()));
            assertThat(streamA.allFrames()).noneMatch(f -> orderBId.toString().equals(f.data().path("order_id").asText()));
            assertThat(streamB.allFrames()).noneMatch(f -> orderAId.toString().equals(f.data().path("order_id").asText()));

            // Order A (PICKED_UP, closer north) has smaller ETA/distance than Order B (READY, goes back to restaurant then south + buffer)
            assertThat(etaA.data().path("eta_minutes").asInt()).isLessThan(etaB.data().path("eta_minutes").asInt());
        }
    }

    private StreamRecorder openSseStream(UUID orderId, String token) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/track"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET()
                .build();
        HttpResponse<java.io.InputStream> res = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(res.statusCode()).isEqualTo(200);
        return new StreamRecorder(res.body(), objectMapper);
    }

    private UUID createOrder(String customerToken, UUID restaurantId, String key, double delivLat, double delivLng)
            throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "restaurant_id", restaurantId.toString(),
                "items", List.of(Map.of("item_name", "Bowl", "quantity", 1, "unit_price", new BigDecimal("200.00"))),
                "delivery_address", "Isolation Ave",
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

    private record SseFrame(String id, String event, JsonNode data) {
    }

    private static final class StreamRecorder implements AutoCloseable {
        private final java.io.InputStream inputStream;
        private final CopyOnWriteArrayList<SseFrame> frames = new CopyOnWriteArrayList<>();
        private final Thread thread;

        private StreamRecorder(java.io.InputStream inputStream, ObjectMapper mapper) {
            this.inputStream = inputStream;
            this.thread = new Thread(() -> {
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
                            frames.add(new SseFrame(id, event, mapper.readTree(data.toString())));
                            id = null;
                            event = null;
                            data.setLength(0);
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "sse-iso-reader");
            this.thread.setDaemon(true);
            this.thread.start();
        }

        private SseFrame awaitEvent(String eventName) {
            await().atMost(Duration.ofSeconds(10)).until(() ->
                    frames.stream().anyMatch(f -> eventName.equals(f.event()))
            );
            return frames.stream().filter(f -> eventName.equals(f.event())).findFirst().orElseThrow();
        }

        private List<SseFrame> allFrames() {
            return frames;
        }

        @Override
        public void close() {
            try {
                inputStream.close();
            } catch (Exception ignored) {
            }
            thread.interrupt();
        }
    }
}
