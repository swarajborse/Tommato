package com.tomato.rider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.dto.RiderEligibilityResult;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderDispatchEligibilityService;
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
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class RedisRiderLocationIntegrationIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private RiderLocationQueryService locationQueryService;
    @Autowired
    private RiderDispatchEligibilityService dispatchEligibilityService;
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
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldStoreUpdateAndSearchNearbyRidersInRedisGeoAndFilterByRadiusAndAvailability() throws Exception {
        String r1Token = registerAndLoginRider("Near Rider", "near1@example.com", 2);
        String r2Token = registerAndLoginRider("Busy Rider", "busy2@example.com", 2);
        String r3Token = registerAndLoginRider("Far Rider", "far3@example.com", 2);
        String neverPingedToken = registerAndLoginRider("Offline New", "new4@example.com", 2);
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        UUID r1Id = getRiderId(r1Token);
        UUID r2Id = getRiderId(r2Token);
        UUID r3Id = getRiderId(r3Token);
        UUID neverPingedId = getRiderId(neverPingedToken);

        // New rider without heartbeat is offline & ineligible
        assertThat(locationQueryService.isRiderOnline(neverPingedId)).isFalse();
        assertThat(dispatchEligibilityService.isEligibleForDispatch(neverPingedId)).isFalse();

        // Ping 1 for Near Rider at Aurangabad center (19.8762, 75.3433)
        mockMvc.perform(post("/api/riders/" + r1Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + r1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"accuracy\": 6.5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rider_id").value(r1Id.toString()))
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.location_updated").value(true));

        // Repeated update moves Near Rider slightly (~0.5 km away)
        mockMvc.perform(post("/api/riders/" + r1Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + r1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8800, \"lng\": 75.3450, \"accuracy\": 5.0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"));

        // Verify direct Redis GEO index updated
        List<Point> geoPos = redisTemplate.opsForGeo().position(locationProperties.geoKey(), r1Id.toString());
        assertThat(geoPos).isNotNull().hasSize(1);
        assertThat(geoPos.get(0).getY()).isBetween(19.879, 19.881);
        assertThat(geoPos.get(0).getX()).isBetween(75.344, 75.346);

        RiderLocationSnapshot snapshot = locationQueryService.getLatestLocation(r1Id).orElseThrow();
        assertThat(snapshot.online()).isTrue();
        assertThat(snapshot.status()).isEqualTo(RiderAvailabilityStatus.AVAILABLE);

        // Busy Rider marks BUSY operationally then sends location ping -> stays BUSY & excluded from dispatch
        mockMvc.perform(patch("/api/riders/me/availability")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + r2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"BUSY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availabilityStatus").value("BUSY"));

        mockMvc.perform(post("/api/riders/" + r2Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + r2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8765, \"lng\": 75.3435}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("BUSY"));

        // Far Rider (~25 km north) -> outside default 5km radius
        mockMvc.perform(post("/api/riders/" + r3Id + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + r3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 20.1000, \"lng\": 75.3433}"))
                .andExpect(status().isOk());

        List<NearbyRiderCandidate> nearby = locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433);
        assertThat(nearby).extracting(NearbyRiderCandidate::riderId).containsExactly(r1Id);
        assertThat(nearby.get(0).remainingCapacity()).isEqualTo(2);

        // Admin nearby HTTP endpoint matches
        mockMvc.perform(get("/api/admin/riders/nearby")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .param("lat", "19.8762")
                        .param("lng", "75.3433"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].rider_id").value(r1Id.toString()));

        // Eligibility checks
        RiderEligibilityResult eligibleR1 = dispatchEligibilityService.checkDispatchEligibility(r1Id);
        assertThat(eligibleR1.eligible()).isTrue();
        assertThat(eligibleR1.remainingCapacity()).isEqualTo(2);

        assertThat(dispatchEligibilityService.isEligibleForDispatch(r2Id)).isFalse();

        // At full capacity -> ineligible & ping returns BUSY
        Rider r1Entity = riderRepository.findById(r1Id).orElseThrow();
        r1Entity.setAssignedOrderCount(2);
        riderRepository.saveAndFlush(r1Entity);

        assertThat(dispatchEligibilityService.isEligibleForDispatch(r1Id)).isFalse();
        assertThat(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433)).isEmpty();
    }

    private UUID getRiderId(String token) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/riders/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("riderId").asText());
    }

    private String registerAndLoginRider(String name, String email, int capacity) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "email", email,
                                "password", "StrongPassword123",
                                "phone", "9876543210",
                                "role", "RIDER",
                                "capacity", capacity
                        ))))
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
                .path("data")
                .path("accessToken")
                .asText();
    }
}
