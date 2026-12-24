package com.tomato.rider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderDispatchEligibilityService;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.rider.service.RiderOfflineDetectionService;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
@TestPropertySource(properties = "tomato.rider.location.offline-monitor-enabled=false")
class RiderOfflineDetectionIT extends BasePostgresIT {

    private static final Instant T0 = Instant.parse("2026-12-24T12:00:00Z");

    @TestConfiguration
    static class ControllableClockConfig {
        @Bean
        @Primary
        MutableTestClock testUtcClock() {
            return new MutableTestClock(T0);
        }
    }

    static class MutableTestClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableTestClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void setNow(Instant now) {
            this.current.set(now);
        }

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
            return current.get();
        }
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MutableTestClock testClock;
    @Autowired
    private RiderOfflineDetectionService offlineDetectionService;
    @Autowired
    private RiderLocationQueryService locationQueryService;
    @Autowired
    private RiderDispatchEligibilityService eligibilityService;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private RiderRepository riderRepository;
    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    @AfterEach
    void cleanup() {
        testClock.setNow(T0);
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
    void shouldTransitionRiderOfflineAfterThresholdExcludeFromSearchAndRecoverOnResumedPing() throws Exception {
        String riderToken = registerAndLoginRider("Offline Lifecycle Rider", "offline-lc@example.com", 2);
        UUID riderId = getRiderId(riderToken);

        // 1. Send valid location ping at T0 (client sends stale timestamp 1 hour ago, server uses T0)
        testClock.setNow(T0);
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433, \"timestamp\": \"2026-12-24T11:00:00Z\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.last_seen").value("2026-12-24T12:00:00Z"));

        // 2. At T0 + 59s (< 60s): sweep finds nothing expired; rider stays online and searchable
        testClock.setNow(T0.plusSeconds(59));
        assertThat(offlineDetectionService.detectAndMarkOfflineRiders()).isEmpty();
        assertThat(locationQueryService.isRiderOnline(riderId)).isTrue();
        assertThat(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433)).hasSize(1);

        // 3. At T0 + 61s (> 60s): rider expires, evicted from GEO & last_seen, PG becomes OFFLINE
        testClock.setNow(T0.plusSeconds(61));
        assertThat(locationQueryService.isRiderOnline(riderId)).isFalse();
        assertThat(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433)).isEmpty();

        List<UUID> expired = offlineDetectionService.detectAndMarkOfflineRiders();
        assertThat(expired).containsExactly(riderId);
        // Repeated sweep is idempotent
        assertThat(offlineDetectionService.detectAndMarkOfflineRiders()).isEmpty();

        Rider afterSweep = riderRepository.findById(riderId).orElseThrow();
        assertThat(afterSweep.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.OFFLINE);
        assertThat(afterSweep.isOperationallyAvailable()).isTrue();
        assertThat(redisTemplate.opsForGeo().position(locationProperties.geoKey(), riderId.toString()))
                .containsOnlyNulls();

        // 4. Rider resumes pings at T0 + 70s -> comes back AVAILABLE and re-enters nearby search
        testClock.setNow(T0.plusSeconds(70));
        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8764, \"lng\": 75.3435}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"));

        assertThat(locationQueryService.isRiderOnline(riderId)).isTrue();
        assertThat(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433)).hasSize(1);
    }

    @Test
    void shouldNeverAllowOperationallyUnavailableInactiveOrAssignedCountResetViaLocationPing() throws Exception {
        String riderToken = registerAndLoginRider("Rule Check Rider", "rules@example.com", 2);
        UUID riderId = getRiderId(riderToken);
        UUID riderUserId = userRepository.findByEmailIgnoreCase("rules@example.com").orElseThrow().getId();
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        // Set assigned_order_count = 1 and ping -> ping must not reset assignedOrderCount
        Rider rider = riderRepository.findById(riderId).orElseThrow();
        rider.setAssignedOrderCount(1);
        riderRepository.saveAndFlush(rider);

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"));
        assertThat(riderRepository.findById(riderId).orElseThrow().getAssignedOrderCount()).isEqualTo(1);

        // Operationally OFFLINE rider sending pings must remain OFFLINE and excluded from search
        mockMvc.perform(patch("/api/riders/me/availability")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"OFFLINE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operationallyAvailable").value(false));

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OFFLINE"));
        assertThat(eligibilityService.isEligibleForDispatch(riderId)).isFalse();
        assertThat(locationQueryService.findNearbyAvailableRiders(19.8762, 75.3433)).isEmpty();

        // Admin deactivation permanently bars dispatch and rejects admin ping on inactive rider
        mockMvc.perform(patch("/api/admin/users/" + riderUserId + "/active")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\": false}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\": 19.8762, \"lng\": 75.3433}"))
                .andExpect(status().isForbidden());
        assertThat(eligibilityService.isEligibleForDispatch(riderId)).isFalse();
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
                .path("data").path("accessToken").asText();
    }
}
