package com.tomato.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class PaymentWebhookSecurityIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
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
        customerToken = registerAndLogin("Sec Customer", "sec-cust@example.com", "CUSTOMER");
        registerAndLogin("Sec Rest", "sec-rest@example.com", "RESTAURANT");

        var restUser = userRepository.findByEmailIgnoreCase("sec-rest@example.com").orElseThrow();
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
    void shouldRejectMissingMalformedTamperedExpiredAndFutureSignaturesAndAuditAttempts() throws Exception {
        UUID orderId = createOrderAndInitiatePayment("sec-key-1");
        String bodyStr = "{\"id\":\"evt_sec_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(orderId);
        byte[] rawBody = bodyStr.getBytes(StandardCharsets.UTF_8);

        // Missing header -> 401
        MvcResult missingRes = mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"))
                .andExpect(jsonPath("$.error.path").value("/api/payments/webhook"))
                .andReturn();
        assertThat(missingRes.getResponse().getContentAsString()).doesNotContain(TEST_WEBHOOK_SECRET);

        // Malformed header -> 401
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "not-a-valid-header")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Invalid signature (wrong secret) -> 401
        long now = Instant.now().getEpochSecond();
        String wrongSecretSig = signWithSecret("completely-wrong-secret", now, rawBody);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", wrongSecretSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Modified body (extra whitespace changes raw bytes) with original signature -> 401
        String validSigForOriginal = webhookSignatureService.computeHeaderValue(now, rawBody);
        byte[] modifiedWhitespace = bodyStr.replace(":", ": ").getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", validSigForOriginal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modifiedWhitespace))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Expired timestamp (now - 301s) -> 401
        long expiredTs = now - 301L;
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(expiredTs, rawBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Future timestamp outside tolerance (refresh now to avoid 1-second wall-clock boundary roll) -> 401
        long futureTs = Instant.now().getEpochSecond() + 305L;
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", webhookSignatureService.computeHeaderValue(futureTs, rawBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Verify payment remained PENDING and no event was stored
        Payment payment = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getPaidAt()).isNull();
        assertThat(paymentWebhookEventRepository.findByProviderEventId("evt_sec_1")).isEmpty();

        List<PaymentWebhookAttempt> attempts = paymentWebhookAttemptRepository.findAll();
        assertThat(attempts).extracting(PaymentWebhookAttempt::getOutcome).containsExactlyInAnyOrder(
                WebhookAttemptOutcome.SIGNATURE_MISSING,
                WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                WebhookAttemptOutcome.SIGNATURE_INVALID,
                WebhookAttemptOutcome.SIGNATURE_INVALID,
                WebhookAttemptOutcome.TIMESTAMP_EXPIRED,
                WebhookAttemptOutcome.TIMESTAMP_FUTURE
        );
    }

    @Test
    void shouldRejectMismatchedAmountCurrencyUnknownOrderMissingPaymentAndKeepUnsupportedEventsUnpaid() throws Exception {
        UUID orderWithPayment = createOrderAndInitiatePayment("sec-key-2");
        UUID orderWithoutPayment = createOrderOnly("sec-key-no-pay");

        // Wrong amount (599.99 != 600.00) -> 400
        String wrongAmountBody = "{\"id\":\"evt_wrong_amt\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":599.99}}"
                .formatted(orderWithPayment);
        postSignedWebhook(wrongAmountBody)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        Payment stillPending = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderWithPayment).orElseThrow();
        assertThat(stillPending.getStatus()).isEqualTo(PaymentStatus.PENDING);
        PaymentWebhookEvent failedEvent = paymentWebhookEventRepository.findByProviderEventId("evt_wrong_amt").orElseThrow();
        assertThat(failedEvent.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.FAILED);

        // Wrong currency (USD != INR) -> 400
        String wrongCurrencyBody = "{\"id\":\"evt_wrong_ccy\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00,\"currency\":\"USD\"}}"
                .formatted(orderWithPayment);
        postSignedWebhook(wrongCurrencyBody)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        // Unknown order -> 404
        String unknownOrderBody = "{\"id\":\"evt_unknown_order\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(UUID.randomUUID());
        postSignedWebhook(unknownOrderBody)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));

        // Missing payment record -> 404
        String missingPayBody = "{\"id\":\"evt_missing_pay\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(orderWithoutPayment);
        postSignedWebhook(missingPayBody)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));

        // Malformed JSON -> 400
        postSignedWebhook("{not-valid-json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        // Unsupported event type -> 200 IGNORED without marking payment succeeded
        String unsupportedBody = "{\"id\":\"evt_unsupported\",\"type\":\"charge.refunded\",\"data\":{\"order_id\":\"%s\",\"amount\":600.00}}"
                .formatted(orderWithPayment);
        postSignedWebhook(unsupportedBody)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acknowledged").value(true))
                .andExpect(jsonPath("$.data.status").value("IGNORED"));

        assertThat(paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderWithPayment).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.PENDING);
        Order order = orderRepository.findById(orderWithPayment).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PLACED);
    }

    private org.springframework.test.web.servlet.ResultActions postSignedWebhook(String body) throws Exception {
        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
        String sig = webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), raw);
        return mockMvc.perform(post("/api/payments/webhook")
                .header("X-Signature", sig)
                .contentType(MediaType.APPLICATION_JSON)
                .content(raw));
    }

    private String signWithSecret(String secret, long ts, byte[] rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((ts + ".").getBytes(StandardCharsets.UTF_8));
        mac.update(rawBody);
        String hex = java.util.HexFormat.of().formatHex(mac.doFinal());
        return "t=" + ts + ",v1=" + hex;
    }

    private UUID createOrderAndInitiatePayment(String idempotencyKey) throws Exception {
        UUID orderId = createOrderOnly(idempotencyKey);
        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\"}"))
                .andExpect(status().isCreated());
        return orderId;
    }

    private UUID createOrderOnly(String idempotencyKey) throws Exception {
        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [
                    {"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00},
                    {"item_name": "Cold Coffee", "quantity": 1, "unit_price": 100.00}
                  ],
                  "delivery_address": "123 Security Test Rd",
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

        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());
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
