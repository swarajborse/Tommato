package com.tomato.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.support.BasePostgresIT;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "tomato.eval.enabled=true",
        "tomato.eval.max-riders=20",
        "tomato.eval.max-restaurants=10",
        "tomato.eval.max-customers=20"
})
class EvalActorsEnabledIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RiderLocationQueryService riderLocationQueryService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private RiderLocationProperties locationProperties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    @AfterEach
    void cleanupEvalActors() {
        redisTemplate.delete(List.of(
                locationProperties.geoKey(),
                locationProperties.lastSeenKey(),
                locationProperties.availabilityKey()
        ));
        jdbcTemplate.execute("DELETE FROM orders WHERE customer_id IN (SELECT c.id FROM customers c JOIN users u ON u.id = c.user_id WHERE u.email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM customers WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM restaurants WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM riders WHERE user_id IN (SELECT id FROM users WHERE email LIKE '%@eval.tomatolive.internal')");
        jdbcTemplate.execute("DELETE FROM users WHERE email LIKE '%@eval.tomatolive.internal'");
    }

    @Test
    void shouldPersistActorsSeedRedisGenerateRealJwtsAndStayRepeatable() throws Exception {
        String payload = """
                {
                  "riders": 3,
                  "restaurants": 2,
                  "customers": 4,
                  "near": { "lat": 19.8762, "lng": 75.3433 },
                  "rider_capacity": 2,
                  "namespace": "evalit"
                }
                """;

        MvcResult firstResult = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.riders.length()").value(3))
                .andExpect(jsonPath("$.data.restaurants.length()").value(2))
                .andExpect(jsonPath("$.data.customers.length()").value(4))
                .andReturn();

        String rawJson = firstResult.getResponse().getContentAsString();
        assertThat(rawJson).doesNotContain("password").doesNotContain("password_hash");

        JsonNode data = objectMapper.readTree(rawJson).path("data");
        String riderId = data.path("riders").get(0).path("id").asText();
        String riderToken = data.path("riders").get(0).path("token").asText();
        int capacity = data.path("riders").get(0).path("capacity").asInt();
        String restaurantId = data.path("restaurants").get(0).path("id").asText();
        String restaurantToken = data.path("restaurants").get(0).path("token").asText();
        String customerToken = data.path("customers").get(0).path("token").asText();

        assertThat(capacity).isEqualTo(2);
        assertThat(riderLocationQueryService.isRiderOnline(UUID.fromString(riderId))).isTrue();
        assertThat(riderLocationQueryService.findNearbyAvailableRiders(19.8762, 75.3433, 5.0, 10))
                .extracting(c -> c.riderId().toString())
                .contains(riderId);

        // Generated JWTs authenticate cleanly through the real Spring Security filter chain.
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("RIDER"));
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + restaurantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("RESTAURANT"));
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("CUSTOMER"));

        // Rider can access their own offers and update location; customer cannot access rider offers.
        mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header("Authorization", "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.offers").isArray());
        mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        // Generated customer can place a real order targeting generated restaurant.
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "eval-it-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [{"item_name": "Masala Dosa", "quantity": 2, "unit_price": 120.00}],
                                  "delivery_address": "Eval Street 1, Tomato City",
                                  "delivery_latitude": 19.88,
                                  "delivery_longitude": 75.35
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PLACED"))
                .andExpect(jsonPath("$.data.total").value(240.00));

        // Repeat call reuses the exact same persisted actor IDs without duplicating records.
        MvcResult secondResult = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data2 = objectMapper.readTree(secondResult.getResponse().getContentAsString()).path("data");
        assertThat(data2.path("riders").get(0).path("id").asText()).isEqualTo(riderId);
        assertThat(data2.path("restaurants").get(0).path("id").asText()).isEqualTo(restaurantId);
        assertThat(data2.path("customers").get(0).path("id").asText())
                .isEqualTo(data.path("customers").get(0).path("id").asText());
    }

    @Test
    void shouldRejectInvalidCountsAndCoordinates() throws Exception {
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "riders": 21,
                                  "restaurants": 1,
                                  "customers": 1,
                                  "near": { "lat": 19.8762, "lng": 75.3433 },
                                  "rider_capacity": 2
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "riders": 1,
                                  "restaurants": 1,
                                  "customers": 1,
                                  "near": { "lat": 95.0, "lng": 75.3433 },
                                  "rider_capacity": 0
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }
}
