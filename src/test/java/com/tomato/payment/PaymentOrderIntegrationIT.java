package com.tomato.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.order.service.OrderPaymentEligibilityChecker;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import com.tomato.payment.security.WebhookSignatureService;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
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
class PaymentOrderIntegrationIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private WebhookSignatureService webhookSignatureService;
    @Autowired
    private OrderPaymentEligibilityChecker paymentEligibilityChecker;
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
    private String otherCustomerToken;
    private String restaurantToken;
    private UUID restaurantId;

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        customerToken = registerAndLogin("Pay Customer", "pay-cust@example.com", "CUSTOMER");
        otherCustomerToken = registerAndLogin("Other Pay Customer", "pay-other@example.com", "CUSTOMER");
        restaurantToken = registerAndLogin("Pay Rest", "pay-rest@example.com", "RESTAURANT");

        var restUser = userRepository.findByEmailIgnoreCase("pay-rest@example.com").orElseThrow();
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
    void shouldRequireVerifiedSucceededWebhookBeforeRestaurantCanAcceptOrder() throws Exception {
        UUID orderId = createSampleOrder("pay-order-key-1");

        // 1. Missing payment record must never be treated as paid
        assertThat(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .isEqualTo(PaymentEligibilityStatus.NOT_FOUND);

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\", \"reason\": \"Accept without payment\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        // Non-customer or non-owner cannot initiate payment
        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherCustomerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\"}"))
                .andExpect(status().isNotFound());

        // 2. Customer initiates pending payment; client amount cannot override server order total (600.00)
        MvcResult initRes = mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\", \"amount\": 1.00}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.data.amount").value(600.00))
                .andExpect(jsonPath("$.data.currency").value("INR"))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andReturn();

        String paymentId = objectMapper.readTree(initRes.getResponse().getContentAsString())
                .path("data").path("id").asText();

        // Repeated initiate returns existing PENDING payment (200)
        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(paymentId))
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        // 3. PENDING payment still blocks restaurant acceptance
        assertThat(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .isEqualTo(PaymentEligibilityStatus.PENDING);

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        // 4. Verified payment.succeeded webhook marks payment SUCCEEDED without mutating order status
        String webhookBody = """
                {
                  "id": "evt_pay_int_1",
                  "type": "payment.succeeded",
                  "data": {
                    "order_id": "%s",
                    "amount": 600.00
                  }
                }
                """.formatted(orderId);
        byte[] rawBody = webhookBody.getBytes(StandardCharsets.UTF_8);
        String signature = webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawBody);

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.acknowledged").value(true))
                .andExpect(jsonPath("$.data.duplicate").value(false))
                .andExpect(jsonPath("$.data.event_id").value("evt_pay_int_1"))
                .andExpect(jsonPath("$.data.status").value("PROCESSED"));

        Payment settled = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow();
        assertThat(settled.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(settled.getPaidAt()).isNotNull();
        assertThat(settled.getAmount()).isEqualByComparingTo(new BigDecimal("600.00"));
        assertThat(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .isEqualTo(PaymentEligibilityStatus.PAID);

        // Order stays PLACED until restaurant accepts; customer cannot accept or change to ACCEPTED
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLACED"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isForbidden());

        // 5. Authorized restaurant can now accept the order
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\", \"reason\": \"Verified payment settled\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"));

        // Payment lookup works for owning customer & restaurant
        mockMvc.perform(get("/api/payments/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
    }

    @Test
    void shouldKeepFailedPaymentIneligibleForAcceptance() throws Exception {
        UUID orderId = createSampleOrder("pay-order-key-2");

        mockMvc.perform(post("/api/payments/initiate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\": \"" + orderId + "\"}"))
                .andExpect(status().isCreated());

        String webhookBody = """
                {
                  "id": "evt_pay_failed_1",
                  "type": "payment.failed",
                  "data": {
                    "order_id": "%s",
                    "amount": 600.00
                  }
                }
                """.formatted(orderId);
        byte[] rawBody = webhookBody.getBytes(StandardCharsets.UTF_8);
        String signature = webhookSignatureService.computeHeaderValue(Instant.now().getEpochSecond(), rawBody);

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PROCESSED"));

        Payment failed = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(failed.getPaidAt()).isNull();
        assertThat(paymentEligibilityChecker.checkAcceptanceEligibility(orderId))
                .isEqualTo(PaymentEligibilityStatus.FAILED);

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));
    }

    private UUID createSampleOrder(String idempotencyKey) throws Exception {
        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [
                    {"item_name": "Paneer Pizza", "quantity": 2, "unit_price": 250.00},
                    {"item_name": "Cold Coffee", "quantity": 1, "unit_price": 100.00}
                  ],
                  "delivery_address": "123 Payment Integration Ave",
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
