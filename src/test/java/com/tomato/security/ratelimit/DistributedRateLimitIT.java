package com.tomato.security.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.support.BasePostgresIT;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
        "tomato.rate-limit.enabled=true",
        "tomato.rate-limit.key-prefix=tomato:rl:it",
        "tomato.rate-limit.auth-login.limit=2",
        "tomato.rate-limit.auth-login.window-seconds=60",
        "tomato.rate-limit.auth-register.limit=2",
        "tomato.rate-limit.auth-register.window-seconds=60",
        "tomato.rate-limit.orders-create.limit=2",
        "tomato.rate-limit.orders-create.window-seconds=60",
        "tomato.rate-limit.rider-location.limit=2",
        "tomato.rate-limit.rider-location.window-seconds=60",
        "tomato.rate-limit.payment-webhook.limit=2",
        "tomato.rate-limit.payment-webhook.window-seconds=60",
        "tomato.rate-limit.support-ask.limit=2",
        "tomato.rate-limit.support-ask.window-seconds=60",
        "tomato.rate-limit.eval-actors.limit=2",
        "tomato.rate-limit.eval-actors.window-seconds=60"
})
class DistributedRateLimitIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RiderLocationProperties locationProperties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final java.util.List<String> createdEvalRiderIds = new java.util.ArrayList<>();

    @BeforeEach
    @AfterEach
    void clearRateLimitKeys() {
        Set<String> keys = redisTemplate.keys("tomato:rl:it:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        if (!createdEvalRiderIds.isEmpty()) {
            Object[] ids = createdEvalRiderIds.toArray();
            redisTemplate.opsForGeo().remove(locationProperties.geoKey(), createdEvalRiderIds.toArray(new String[0]));
            redisTemplate.opsForZSet().remove(locationProperties.lastSeenKey(), ids);
            redisTemplate.opsForHash().delete(locationProperties.availabilityKey(), ids);
            createdEvalRiderIds.clear();
        }
        jdbcTemplate.execute("DELETE FROM orders WHERE customer_id IN (SELECT c.id FROM customers c JOIN users u ON u.id = c.user_id WHERE u.email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM customers WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM restaurants WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM riders WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM users WHERE email LIKE '%@eval.tomatolive.internal'");
    }

    @Test
    void sharesQuotaAcrossIndependentLimiterInstancesSetsTtlAndResetsAfterWindow() {
        AtomicReference<Instant> nowRef = new AtomicReference<>(Instant.parse("2026-12-27T08:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return nowRef.get();
            }
        };
        RateLimitProperties props = new RateLimitProperties(
                true, "tomato:rl:it", false, 1, null, null, null, null, null, null, null
        );
        RedisRateLimiter instanceA = new RedisRateLimiter(redisTemplate, props, new SimpleMeterRegistry(), mutableClock);
        RedisRateLimiter instanceB = new RedisRateLimiter(redisTemplate, props, new SimpleMeterRegistry(), mutableClock);
        RateLimitPolicy policy = new RateLimitPolicy("shared_test", 2, 10L);

        RateLimitDecision d1 = instanceA.checkAndConsume(policy, "ip:192.0.2.1");
        RateLimitDecision d2 = instanceB.checkAndConsume(policy, "ip:192.0.2.1");
        RateLimitDecision d3 = instanceA.checkAndConsume(policy, "ip:192.0.2.1");

        assertThat(d1.allowed()).isTrue();
        assertThat(d1.remaining()).isEqualTo(1L);
        assertThat(d2.allowed()).isTrue();
        assertThat(d2.remaining()).isEqualTo(0L);
        assertThat(d3.allowed()).isFalse();
        assertThat(d3.retryAfterSeconds()).isBetween(1L, 10L);

        Set<String> createdKeys = redisTemplate.keys("tomato:rl:it:shared_test:ip:192.0.2.1:*");
        assertThat(createdKeys).hasSize(1);
        Long ttl = redisTemplate.getExpire(createdKeys.iterator().next(), TimeUnit.SECONDS);
        assertThat(ttl).isNotNull().isBetween(1L, 10L);

        // Next fixed window starts at +10s.
        nowRef.set(nowRef.get().plusSeconds(11));
        RateLimitDecision d4 = instanceB.checkAndConsume(policy, "ip:192.0.2.1");
        assertThat(d4.allowed()).isTrue();
        assertThat(d4.remaining()).isEqualTo(1L);
    }

    @Test
    void enforcesIpScopedLimitsOnLoginRegisterWebhookAndEval() throws Exception {
        // Login: 2 allowed (returning 401 on bad creds), 3rd returns 429 with headers
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"missing@example.com\",\"password\":\"wrong\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("X-RateLimit-Limit", "2"))
                    .andExpect(header().string("X-RateLimit-Remaining", Integer.toString(1 - i)));
        }
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"missing@example.com\",\"password\":\"wrong\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("X-RateLimit-Limit", "2"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"))
                .andExpect(jsonPath("$.error.code").value("TOO_MANY_REQUESTS"));

        // Register: 2 allowed (400 validation), 3rd returns 429
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/auth/register")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("X-RateLimit-Limit", "2"));
        }
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"));

        // Payment webhook: 2 allowed (401 unsigned), 3rd returns 429
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/payments/webhook")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"id\":\"evt_1\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("X-RateLimit-Limit", "2"));
        }
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"evt_1\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"));

        // Eval enabled: 2 allowed (400 on empty body), 3rd returns 429
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/eval/actors")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("X-RateLimit-Limit", "2"));
        }
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"));
    }

    @Test
    void enforcesPerUserAndPerRiderScopesIndependentlyForOrdersLocationAndSupport() throws Exception {
        MvcResult actorsResult = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "riders": 2,
                                  "restaurants": 1,
                                  "customers": 2,
                                  "near": {"lat": 19.8762, "lng": 75.3433},
                                  "rider_capacity": 2,
                                  "namespace": "rlit"
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode data = objectMapper.readTree(actorsResult.getResponse().getContentAsString()).get("data");
        String customerAToken = data.get("customers").get(0).get("token").asText();
        String customerBToken = data.get("customers").get(1).get("token").asText();
        String riderAId = data.get("riders").get(0).get("id").asText();
        String riderAToken = data.get("riders").get(0).get("token").asText();
        String riderBId = data.get("riders").get(1).get("id").asText();
        String riderBToken = data.get("riders").get(1).get("token").asText();
        createdEvalRiderIds.add(riderAId);
        createdEvalRiderIds.add(riderBId);
        String restaurantId = data.get("restaurants").get(0).get("id").asText();

        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "delivery_address": "12 MG Road",
                  "delivery_latitude": 19.88,
                  "delivery_longitude": 75.35,
                  "items": [{"item_name": "Biryani", "quantity": 1, "unit_price": 250.00}]
                }
                """.formatted(restaurantId);

        // Customer A: 2 orders succeed, 3rd gets 429
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/orders")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                            .header("Idempotency-Key", "rl-a-" + UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(orderBody))
                    .andExpect(status().isCreated())
                    .andExpect(header().string("X-RateLimit-Limit", "2"));
        }
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .header("Idempotency-Key", "rl-a-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));

        // Customer B is unaffected
        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken)
                        .header("Idempotency-Key", "rl-b-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-RateLimit-Remaining", "1"));

        // Rider A: 2 GPS pings succeed, 3rd gets 429; Rider B unaffected
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/riders/" + riderAId + "/location")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"accuracy\": 5.0}"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("X-RateLimit-Limit", "2"));
        }
        mockMvc.perform(post("/api/riders/" + riderAId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"accuracy\": 5.0}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));

        mockMvc.perform(post("/api/riders/" + riderBId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"accuracy\": 5.0}"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Remaining", "1"));

        // AI Support: Customer A 2 allowed (404 missing order), 3rd gets 429; Customer B unaffected
        String askBody = "{\"order_id\":\"" + UUID.randomUUID() + "\",\"question\":\"Where is my order?\"}";
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/support/ask")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(askBody))
                    .andExpect(status().isNotFound())
                    .andExpect(header().string("X-RateLimit-Limit", "2"));
        }
        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(askBody))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(askBody))
                .andExpect(status().isNotFound())
                .andExpect(header().string("X-RateLimit-Remaining", "1"));
    }
}
