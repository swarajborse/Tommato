package com.tomato.rider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class RiderSecurityAndValidationIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private RiderLocationQueryService locationQueryService;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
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
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldEnforceOwnershipAndRoleRestrictionsOnLocationAndNearbyEndpoints() throws Exception {
        String rider1Token = registerAndLogin("Sec Rider 1", "rsec1@example.com", "RIDER", 2);
        String rider2Token = registerAndLogin("Sec Rider 2", "rsec2@example.com", "RIDER", 2);
        String customerToken = registerAndLogin("Sec Cust", "csec@example.com", "CUSTOMER", null);
        String restaurantToken = registerAndLogin("Sec Rest", "restsec@example.com", "RESTAURANT", null);
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        UUID rider1Id = getRiderId(rider1Token);
        UUID rider2Id = getRiderId(rider2Token);

        // Unauthenticated -> 401
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isUnauthorized());

        // Rider updates own location -> 200
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + rider1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"accuracy\": 4.2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rider_id").value(rider1Id.toString()));

        // Rider spoofing another rider ID -> 403 FORBIDDEN
        mockMvc.perform(post("/api/riders/" + rider2Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + rider1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        // Customer & Restaurant forbidden from rider location & admin nearby endpoints
        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/riders/" + rider1Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/admin/riders/nearby")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + rider1Token)
                        .param("lat", "19.8762")
                        .param("lng", "75.3433"))
                .andExpect(status().isForbidden());

        // Admin explicitly allowed on location ingestion & nearby inspection
        mockMvc.perform(post("/api/riders/" + rider2Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8770, \"lng\": 75.3440}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rider_id").value(rider2Id.toString()));
    }

    @Test
    void shouldRejectInvalidCoordinatesAndSupportTenRiderChallengeCapacitySetup() throws Exception {
        String riderToken = registerAndLogin("Val Rider", "rval@example.com", "RIDER", 2);
        UUID riderId = getRiderId(riderToken);

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 95.0, \"lng\": 75.3433}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 185.0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"accuracy\": 0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        // Boundary lat=90.0 clamped safely for Web Mercator index without Redis error
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 90.0, \"lng\": 180.0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.location_updated").value(true));

        // Simulate 10 challenge riders near (19.8762, 75.3433) with capacity=2
        for (int i = 0; i < 10; i++) {
            String token = registerAndLogin("Challenge Rider " + i, "challenge-r" + i + "@example.com", "RIDER", 2);
            UUID id = getRiderId(token);
            double offset = i * 0.001;
            mockMvc.perform(post("/api/riders/" + id + "/location")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"lat\": " + (19.8762 + offset) + ", \"lng\": " + (75.3433 + offset) + "}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("AVAILABLE"));
        }

        List<NearbyRiderCandidate> candidates = locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433);
        assertThat(candidates).hasSize(10);
        assertThat(candidates).allSatisfy(c -> {
            assertThat(c.capacity()).isEqualTo(2);
            assertThat(c.assignedOrderCount()).isZero();
            assertThat(c.remainingCapacity()).isEqualTo(2);
        });
    }

    private UUID getRiderId(String token) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/riders/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("riderId").asText());
    }

    private String registerAndLogin(String name, String email, String role, Integer capacity) throws Exception {
        Map<String, Object> payload = capacity != null
                ? Map.of(
                        "name", name,
                        "email", email,
                        "password", "StrongPassword123",
                        "phone", "9876543210",
                        "role", role,
                        "capacity", capacity)
                : Map.of(
                        "name", name,
                        "email", email,
                        "password", "StrongPassword123",
                        "phone", "9876543210",
                        "role", role);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated());
        return login(email, "StrongPassword123");
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();
    }
}
