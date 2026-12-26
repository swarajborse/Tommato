package com.tomato.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.enums.DispatchOutboxStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.order.enums.OrderStatus;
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
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
        "tomato.eval.enabled=true",
        "tomato.eval.max-riders=10",
        "tomato.eval.max-restaurants=5",
        "tomato.eval.max-customers=10",
        "tomato.dispatch.worker-enabled=false"
})
class ExtendedConcurrencyAuditIT extends BasePostgresIT {

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private RiderLocationQueryService locationQueryService;
    @Autowired
    private DispatchWorkerService dispatchWorkerService;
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
    void shouldHandleConcurrentRiderLocationUpdatesWithoutCorruptingState() throws Exception {
        JsonNode actors = bootstrapActors(1, 0, 0, 2, "cloc");
        String riderId = actors.path("riders").get(0).path("id").asText();
        String riderToken = actors.path("riders").get(0).path("token").asText();

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final double lat = 19.8762 + (i * 0.0005);
                final double lng = 75.3433 + (i * 0.0005);
                futures.add(pool.submit((Callable<Integer>) () -> {
                    ready.countDown();
                    start.await();
                    ResponseEntity<String> resp = postJson(
                            "/api/riders/" + riderId + "/location",
                            "{\"lat\":" + lat + ",\"lng\":" + lng + ",\"accuracy\":5.0}",
                            riderToken
                    );
                    return resp.getStatusCode().value();
                }));
            }
            ready.await();
            start.countDown();
            for (Future<Integer> f : futures) {
                assertThat(f.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }

        UUID riderUuid = UUID.fromString(riderId);
        assertThat(locationQueryService.isRiderOnline(riderUuid)).isTrue();
        assertThat(riderRepository.findById(riderUuid).orElseThrow().getAssignedOrderCount()).isZero();
    }

    @Test
    void shouldAllowOnlyOneConcurrentPickedUpTransition() throws Exception {
        JsonNode actors = bootstrapActors(1, 1, 1, 2, "cpup");
        String riderId = actors.path("riders").get(0).path("id").asText();
        String riderToken = actors.path("riders").get(0).path("token").asText();
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String restToken = actors.path("restaurants").get(0).path("token").asText();
        String custToken = actors.path("customers").get(0).path("token").asText();

        String orderId = prepareReadyOrder(custToken, restId, restToken, "cpup-1", 220.00);
        UUID orderUuid = UUID.fromString(orderId);
        DispatchOutboxEvent outbox = outboxRepository.findByOrderIdOrderByCreatedAtAsc(orderUuid).get(0);
        dispatchWorkerService.processOutboxEvent(outbox.getId());
        var initialOffers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderUuid);
        assertThat(initialOffers).hasSize(1);

        UUID offerId = initialOffers.get(0).getId();
        assertThat(postJson("/api/riders/" + riderId + "/offers/" + offerId + "/accept", "{}", riderToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return postJson(
                            "/api/orders/" + orderId + "/status",
                            "{\"status\":\"PICKED_UP\",\"reason\":\"Concurrent pickup\"}",
                            riderToken
                    ).getStatusCode().value();
                }));
            }
            ready.await();
            start.countDown();
            for (Future<Integer> f : futures) {
                statuses.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(threads - 1);
        long pickedUpHistoryCount = orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderUuid).stream()
                .filter(h -> h.getNewStatus() == OrderStatus.PICKED_UP)
                .count();
        assertThat(pickedUpHistoryCount).isEqualTo(1);
    }

    @Test
    void shouldRecoverAndDispatchOrderAfterExpiredWorkerLease() throws Exception {
        JsonNode actors = bootstrapActors(1, 1, 1, 2, "cretry");
        String riderId = actors.path("riders").get(0).path("id").asText();
        String restId = actors.path("restaurants").get(0).path("id").asText();
        String restToken = actors.path("restaurants").get(0).path("token").asText();
        String custToken = actors.path("customers").get(0).path("token").asText();

        String orderId = prepareReadyOrder(custToken, restId, restToken, "cretry-1", 190.00);
        UUID orderUuid = UUID.fromString(orderId);
        DispatchOutboxEvent outbox = outboxRepository.findByOrderIdOrderByCreatedAtAsc(orderUuid).get(0);

        // Simulate a crashed worker leaving an expired PROCESSING lease with zero active offer.
        jdbcTemplate.update("DELETE FROM dispatch_offers WHERE order_id = ?", orderUuid);
        jdbcTemplate.update("UPDATE dispatch_workflows SET status = 'PENDING', current_attempt = 0 WHERE order_id = ?", orderUuid);
        jdbcTemplate.update(
                "UPDATE dispatch_outbox_events SET status = 'PROCESSING', locked_until = ?, retry_count = 1, processed_at = NULL WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(5)),
                outbox.getId()
        );

        // Either this direct worker or a concurrently active cached scheduler reclaims the expired lease once.
        dispatchWorkerService.processOutboxEvent(outbox.getId());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() -> {
            DispatchOutboxEvent completed = outboxRepository.findById(outbox.getId()).orElseThrow();
            assertThat(completed.getStatus()).isEqualTo(DispatchOutboxStatus.PROCESSED);
            var offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderUuid);
            assertThat(offers).hasSize(1);
            assertThat(offers.get(0).getRider().getId().toString()).isEqualTo(riderId);
        });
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
        ResponseEntity<String> resp = postJson("/api/eval/actors", body, null);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return objectMapper.readTree(resp.getBody()).path("data");
    }

    private String prepareReadyOrder(String custToken, String restId, String restToken, String idemKey, double price) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(custToken);
        headers.set("Idempotency-Key", idemKey);
        String body = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "Audit Dish", "quantity": 1, "unit_price": %.2f}],
                  "delivery_address": "Audit Street 1, Tomato City",
                  "delivery_latitude": 19.8820,
                  "delivery_longitude": 75.3510
                }
                """.formatted(restId, price);
        ResponseEntity<String> orderResp = restTemplate.postForEntity("/api/orders", new HttpEntity<>(body, headers), String.class);
        assertThat(orderResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String orderId = objectMapper.readTree(orderResp.getBody()).path("data").path("id").asText();

        assertThat(postJson("/api/payments/initiate", "{\"order_id\":\"" + orderId + "\"}", custToken)
                .getStatusCode().value()).isIn(200, 201);

        String rawWebhook = "{\"id\":\"evt-" + idemKey + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
                + orderId + "\",\"amount\":" + String.format(java.util.Locale.ROOT, "%.2f", price) + ",\"currency\":\"INR\"}}";
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TEST_WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String hex = HexFormat.of().formatHex(mac.doFinal((ts + "." + rawWebhook).getBytes(StandardCharsets.UTF_8)));
        HttpHeaders whHeaders = new HttpHeaders();
        whHeaders.setContentType(MediaType.APPLICATION_JSON);
        whHeaders.set("X-Signature", "t=" + ts + ",v1=" + hex);
        assertThat(restTemplate.postForEntity("/api/payments/webhook", new HttpEntity<>(rawWebhook, whHeaders), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(postJson("/api/orders/" + orderId + "/status", "{\"status\":\"ACCEPTED\",\"reason\":\"ok\"}", restToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(postJson("/api/orders/" + orderId + "/status", "{\"status\":\"READY\",\"reason\":\"ok\"}", restToken)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        return orderId;
    }

    private ResponseEntity<String> postJson(String path, String json, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.postForEntity(path, new HttpEntity<>(json, headers), String.class);
    }
}
