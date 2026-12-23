package com.tomato.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.entity.PaymentWebhookAttempt;
import com.tomato.payment.entity.PaymentWebhookEvent;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.enums.WebhookAttemptOutcome;
import com.tomato.payment.enums.WebhookProcessingStatus;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import com.tomato.payment.security.WebhookSignatureService;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
class PaymentWebhookIdempotencyAndConcurrencyIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private WebhookSignatureService webhookSignatureService;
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

    private String customerToken;
    private UUID restaurantId;

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        customerToken = registerAndLogin("Idem Customer", "idem-cust@example.com", "CUSTOMER");
        registerAndLogin("Idem Rest", "idem-rest@example.com", "RESTAURANT");

        var restUser = userRepository.findByEmailIgnoreCase("idem-rest@example.com").orElseThrow();
        restaurantId = restaurantRepository.findByUserId(restUser.getId()).orElseThrow().getId();
    }

    @AfterEach
    void cleanup() {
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
    void shouldEnforceIdempotentReplayPayloadConflictExpiredReplayAndSecondEventRejection() throws Exception {
        UUID order1 = createOrderAndInitiatePayment("wh-idem-1");
        UUID order2 = createOrderAndInitiatePayment("wh-idem-2");

        String originalBody = "{\"id\":\"evt_replay_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(order1);
        byte[] rawOriginal = originalBody.getBytes(StandardCharsets.UTF_8);

        // 1. Initial delivery -> processed once
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawOriginal))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawOriginal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acknowledged").value(true))
                .andExpect(jsonPath("$.data.duplicate").value(false))
                .andExpect(jsonPath("$.data.status").value("PROCESSED"));

        Payment firstSettled = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(order1).orElseThrow();
        Instant firstPaidAt = firstSettled.getPaidAt();
        assertThat(firstPaidAt).isNotNull();

        // 2. Replay with same event ID & identical payload within tolerance -> duplicate:true, no mutation
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawOriginal))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawOriginal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acknowledged").value(true))
                .andExpect(jsonPath("$.data.duplicate").value(true))
                .andExpect(jsonPath("$.data.status").value("PROCESSED"));

        Payment afterReplay = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(order1).orElseThrow();
        assertThat(afterReplay.getPaidAt()).isEqualTo(firstPaidAt);

        // 3. Same event ID with different payload (different order_id) -> 409 WEBHOOK_PAYLOAD_CONFLICT
        String conflictingBody = "{\"id\":\"evt_replay_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(order2);
        byte[] rawConflicting = conflictingBody.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawConflicting))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawConflicting))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("WEBHOOK_PAYLOAD_CONFLICT"));

        assertThat(paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(order2).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.PENDING);

        // 4. Replay of same event with expired timestamp -> 401 rejected even though event exists
        long expiredTs = Instant.now().getEpochSecond() - 301L;
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(expiredTs, rawOriginal))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawOriginal))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // 5. Different event ID targeting already-paid order1 -> 409 PAYMENT_CONFLICT
        String secondEventBody = "{\"id\":\"evt_replay_2_diff\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(order1);
        byte[] rawSecond = secondEventBody.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawSecond))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawSecond))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_CONFLICT"));

        List<PaymentWebhookAttempt> attempts = paymentWebhookAttemptRepository.findByProviderEventIdOrderByCreatedAtAsc("evt_replay_1");
        assertThat(attempts).extracting(PaymentWebhookAttempt::getOutcome).containsExactly(
                WebhookAttemptOutcome.PROCESSED,
                WebhookAttemptOutcome.DUPLICATE_ACKNOWLEDGED,
                WebhookAttemptOutcome.PAYLOAD_CONFLICT
        );
    }

    @Test
    void shouldRollbackPaymentChangesWhenProcessingFailsWithoutPoisoningSubsequentValidEvent() throws Exception {
        UUID orderId = createOrderAndInitiatePayment("wh-rollback-1");

        // Amount mismatch fails business validation inside REQUIRES_NEW tx
        String badBody = "{\"id\":\"evt_bad_amt_rb\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":10.00}}"
                .formatted(orderId);
        byte[] rawBad = badBody.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawBad))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBad))
                .andExpect(status().isBadRequest());

        // Payment remained PENDING, while FAILED event record persisted outside rolled-back tx
        Payment pending = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(pending.getPaidAt()).isNull();

        PaymentWebhookEvent failed = paymentWebhookEventRepository.findByProviderEventId("evt_bad_amt_rb").orElseThrow();
        assertThat(failed.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.FAILED);

        // New valid event cleanly settles the order
        String goodBody = "{\"id\":\"evt_recover_ok\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(orderId);
        byte[] rawGood = goodBody.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawGood))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawGood))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PROCESSED"));

        assertThat(paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void shouldProcessConcurrentIdenticalWebhooksOnceUnderPostgresUniqueConstraint() throws Exception {
        UUID orderId = createOrderAndInitiatePayment("wh-concurrent-1");
        String eventId = "evt_concurrent_8_" + UUID.randomUUID();
        String body = "{\"id\":\"%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(eventId, orderId);
        byte[] rawBody = body.getBytes(StandardCharsets.UTF_8);
        String signature = webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawBody);

        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> {
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.APPLICATION_JSON);
                    headers.set("X-Signature", signature);
                    ready.countDown();
                    start.await();
                    return restTemplate.exchange(
                            "/api/payments/webhook",
                            HttpMethod.POST,
                            new HttpEntity<>(rawBody, headers),
                            String.class
                    );
                });
            }

            List<Future<ResponseEntity<String>>> futures = tasks.stream().map(executor::submit).toList();
            ready.await();
            start.countDown();

            int primaryProcessed = 0;
            int duplicateAcknowledged = 0;
            for (Future<ResponseEntity<String>> future : futures) {
                ResponseEntity<String> res = future.get();
                assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
                JsonNode data = objectMapper.readTree(res.getBody()).path("data");
                assertThat(data.path("acknowledged").asBoolean()).isTrue();
                if (data.path("duplicate").asBoolean()) {
                    duplicateAcknowledged++;
                } else {
                    primaryProcessed++;
                }
            }

            assertThat(primaryProcessed).isEqualTo(1);
            assertThat(duplicateAcknowledged).isEqualTo(threads - 1);

            PaymentWebhookEvent eventRow = paymentWebhookEventRepository.findByProviderEventId(eventId).orElseThrow();
            assertThat(eventRow.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);

            Payment settled = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow();
            assertThat(settled.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
            Order order = orderRepository.findById(orderId).orElseThrow();
            assertThat(order.getStatus()).isEqualTo(OrderStatus.PLACED);
        } finally {
            executor.shutdownNow();
        }
    }

    private UUID createOrderAndInitiatePayment(String idempotencyKey) throws Exception {
        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [
                    {"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00},
                    {"item_name": "Cold Coffee", "quantity": 1, "unit_price": 100.00}
                  ],
                  "delivery_address": "456 Concurrency Ln",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantId);

        MvcResult result = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();

        UUID orderId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());

        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\"}"))
                .andExpect(status().isCreated());

        return orderId;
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

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "StrongPassword123"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .path("data")
                .path("accessToken")
                .asText();
    }
}
