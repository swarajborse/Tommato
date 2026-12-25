package com.tomato.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

class OrderTrackingSseFoundationIT extends BasePostgresIT {

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private OrderItemRepository orderItemRepository;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderIdempotencyRepository orderIdempotencyRepository;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private RestaurantRepository restaurantRepository;
    @Autowired
    private RiderRepository riderRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;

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
    void shouldEnforceAuthorizationBeforeStreamAndDeliverInitialCommittedSseSnapshot() throws Exception {
        String custToken = registerAndLogin("Track Cust", "tr-cust1@test.com", "CUSTOMER", Map.of());
        String otherCustToken = registerAndLogin("Other Cust", "tr-cust2@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("Track Rest", "tr-rest1@test.com", "RESTAURANT", Map.of(
                "restaurantName", "SSE Bistro", "address", "Center", "latitude", 19.8762, "longitude", 75.3433
        ));
        String otherRestToken = registerAndLogin("Other Rest", "tr-rest2@test.com", "RESTAURANT", Map.of(
                "restaurantName", "Other Bistro", "address", "East", "latitude", 19.8900, "longitude", 75.3600
        ));
        String riderToken = registerAndLogin("Track Rider", "tr-rider1@test.com", "RIDER", Map.of("capacity", 2));
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        UUID restId = restaurantRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("tr-rest1@test.com").orElseThrow().getId()
        ).orElseThrow().getId();
        UUID riderId = riderRepository.findByUserId(
                userRepository.findByEmailIgnoreCase("tr-rider1@test.com").orElseThrow().getId()
        ).orElseThrow().getId();

        UUID orderId = createOrder(custToken, restId, "tr-key-1");

        // Pre-attach assigned rider and ping location to verify initial snapshot carries rider coordinates
        Order order = orderRepository.findById(orderId).orElseThrow();
        Rider rider = riderRepository.findById(riderId).orElseThrow();
        order.setAssignedRider(rider);
        order.setAssignedAt(Instant.now());
        orderRepository.saveAndFlush(order);
        postJson("/api/riders/" + riderId + "/location", "{\"lat\": 19.8788, \"lng\": 75.3444, \"accuracy\": 5.0}", riderToken);

        // Unauthorized & wrong-owner requests must return proper HTTP error BEFORE opening stream even with Accept: text/event-stream
        assertThat(getStatus("/api/orders/" + orderId + "/track", null)).isEqualTo(401);
        assertThat(getStatus("/api/orders/" + orderId + "/track", riderToken)).isEqualTo(403);
        assertThat(getStatus("/api/orders/" + orderId + "/track", otherCustToken)).isEqualTo(404);
        assertThat(getStatus("/api/orders/" + orderId + "/track", otherRestToken)).isEqualTo(404);

        // Admin & owning restaurant succeed too; owning customer receives real text/event-stream initial snapshot
        assertFirstSnapshotEvent(adminToken, orderId);
        assertFirstSnapshotEvent(restToken, orderId);

        JsonNode customerSnapshot = assertFirstSnapshotEvent(custToken, orderId);
        assertThat(customerSnapshot.path("order_id").asText()).isEqualTo(orderId.toString());
        assertThat(customerSnapshot.path("order_status").asText()).isEqualTo("PLACED");
        assertThat(customerSnapshot.path("rider").path("id").asText()).isEqualTo(riderId.toString());
        assertThat(customerSnapshot.path("rider").path("location_available").asBoolean()).isTrue();
        assertThat(customerSnapshot.path("rider").path("lat").asDouble()).isCloseTo(19.8788, Offset.offset(0.0001));
        assertThat(customerSnapshot.path("rider").path("lng").asDouble()).isCloseTo(75.3444, Offset.offset(0.0001));
    }

    private JsonNode assertFirstSnapshotEvent(String token, UUID orderId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/track"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET()
                .build();

        HttpResponse<java.io.InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains(MediaType.TEXT_EVENT_STREAM_VALUE);

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String eventName = null;
            String dataLine = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) {
                    eventName = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:")) {
                    dataLine = line.substring("data:".length()).trim();
                } else if (line.isBlank() && dataLine != null) {
                    assertThat(eventName).isEqualTo("snapshot");
                    return objectMapper.readTree(dataLine);
                }
            }
            throw new AssertionError("SSE stream closed before delivering snapshot event");
        }
    }

    private int getStatus(String path, String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET();
        if (bearerToken != null) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private UUID createOrder(String customerToken, UUID restaurantId, String key) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "restaurant_id", restaurantId.toString(),
                "items", List.of(Map.of("item_name", "Dosa", "quantity", 1, "unit_price", new BigDecimal("180.00"))),
                "delivery_address", "Track Street 1",
                "delivery_latitude", 19.8820,
                "delivery_longitude", 75.3500
        ));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        return UUID.fromString(objectMapper.readTree(response.body()).path("data").path("id").asText());
    }

    private void postJson(String path, String jsonBody, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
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
        return login(email, "StrongPassword123");
    }

    private String login(String email, String password) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/auth/login"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                        "email", email,
                        "password", password
                ))))
                .build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        return objectMapper.readTree(res.body()).path("data").path("accessToken").asText();
    }
}
