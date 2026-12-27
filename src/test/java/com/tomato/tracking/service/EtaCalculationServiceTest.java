package com.tomato.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.tomato.order.enums.OrderStatus;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.dto.TrackedOrderState;
import com.tomato.tracking.dto.TrackedRiderDto;
import com.tomato.tracking.dto.TrackingEtaDto;
import com.tomato.tracking.dto.TrackingSnapshotResponse;
import com.tomato.tracking.metrics.TrackingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

class EtaCalculationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final TrackingMetrics metrics = new TrackingMetrics(meterRegistry);
    private final EtaCalculationService etaService = new EtaCalculationService(
            new TrackingProperties(
                    new TrackingProperties.SseProperties(1800000L, 15000L, 20, 5000),
                    new TrackingProperties.EtaProperties(30.0, 3, 5.0),
                    true
            ),
            metrics
    );

    @Test
    void shouldComputeAccurateHaversineDistanceAndRejectInvalidCoordinates() {
        double samePoint = etaService.calculateDistanceKm(19.8762, 75.3433, 19.8762, 75.3433);
        assertThat(samePoint).isCloseTo(0.0, Offset.offset(0.001));

        // ~0.04496 deg lat difference ≈ 5.0 km
        double fiveKmApprox = etaService.calculateDistanceKm(19.8762, 75.3433, 19.9212, 75.3433);
        assertThat(fiveKmApprox).isCloseTo(5.0, Offset.offset(0.05));

        assertThatThrownBy(() -> etaService.calculateDistanceKm(95.0, 75.3433, 19.87, 75.34))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldCalculatePrePickupWithBufferAndPostPickupWithoutBuffer() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        // Restaurant at (19.8762, 75.3433), Delivery 5 km north (~19.9212), Rider ~2.5 km south (19.8537)
        TrackedOrderState readyState = new TrackedOrderState(
                orderId, OrderStatus.READY, riderId, 19.8762, 75.3433, 19.9212, 75.3433
        );
        RiderLocationSnapshot riderLoc = new RiderLocationSnapshot(
                riderId, 19.8537, 75.3433, NOW.minusSeconds(3), RiderAvailabilityStatus.AVAILABLE, true
        );

        // Pre-pickup distance ≈ 7.51 km @ 30 km/h => ceil(15.02 + 3) = 19 min
        TrackingEtaDto prePickup = etaService.calculateEta(readyState, riderLoc, NOW);
        assertThat(prePickup.available()).isTrue();
        assertThat(prePickup.isEstimate()).isTrue();
        assertThat(prePickup.distanceKm()).isCloseTo(7.51, Offset.offset(0.05));
        assertThat(prePickup.minutes()).isEqualTo(19);
        assertThat(prePickup.calculatedAt()).isEqualTo(NOW);

        // After pickup: rider already at restaurant (19.8762), delivery 5 km north => 5.0 km @ 30 km/h = 10 min (no buffer)
        TrackedOrderState pickedUpState = new TrackedOrderState(
                orderId, OrderStatus.PICKED_UP, riderId, 19.8762, 75.3433, 19.9212, 75.3433
        );
        RiderLocationSnapshot atRestaurantLoc = new RiderLocationSnapshot(
                riderId, 19.8762, 75.3433, NOW.minusSeconds(2), RiderAvailabilityStatus.BUSY, true
        );
        TrackingEtaDto postPickup = etaService.calculateEta(pickedUpState, atRestaurantLoc, NOW);
        assertThat(postPickup.available()).isTrue();
        assertThat(postPickup.distanceKm()).isCloseTo(5.0, Offset.offset(0.1));
        assertThat(postPickup.minutes()).isEqualTo(10);
    }

    @Test
    void shouldHandleUnassignedStaleMissingCoordsInvalidSpeedAndJsonSerialization() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        // Unassigned
        TrackingEtaDto unassigned = etaService.calculateEta(
                new TrackedOrderState(orderId, OrderStatus.PLACED, null, 19.87, 75.34, 19.90, 75.35),
                null,
                NOW
        );
        assertThat(unassigned.available()).isFalse();
        assertThat(unassigned.minutes()).isNull();

        // Stale location -> failure counter increments
        TrackingEtaDto stale = etaService.calculateEta(
                new TrackedOrderState(orderId, OrderStatus.PICKED_UP, riderId, 19.87, 75.34, 19.90, 75.35),
                new RiderLocationSnapshot(riderId, 19.88, 75.34, NOW.minusSeconds(120), RiderAvailabilityStatus.OFFLINE, false),
                NOW
        );
        assertThat(stale.available()).isFalse();
        assertThat(stale.reason()).containsIgnoringCase("stale");

        // Missing destination coordinates -> failure counter increments
        TrackingEtaDto missingCoords = etaService.calculateEta(
                new TrackedOrderState(orderId, OrderStatus.PICKED_UP, riderId, 19.87, 75.34, null, 75.35),
                new RiderLocationSnapshot(riderId, 19.88, 75.34, NOW, RiderAvailabilityStatus.BUSY, true),
                NOW
        );
        assertThat(missingCoords.available()).isFalse();

        // Invalid speed config (0.0 km/h) -> failure counter increments & unavailable returned cleanly
        EtaCalculationService invalidSpeedService = new EtaCalculationService(
                new TrackingProperties(
                        new TrackingProperties.SseProperties(1800000L, 15000L, 20, 5000),
                        new TrackingProperties.EtaProperties(0.0, 3, 5.0),
                        true
                ),
                metrics
        );
        TrackingEtaDto badSpeed = invalidSpeedService.calculateEta(
                new TrackedOrderState(orderId, OrderStatus.PICKED_UP, riderId, 19.87, 75.34, 19.90, 75.35),
                new RiderLocationSnapshot(riderId, 19.88, 75.34, NOW, RiderAvailabilityStatus.BUSY, true),
                NOW
        );
        assertThat(badSpeed.available()).isFalse();
        assertThat(meterRegistry.counter("tomato.tracking.eta.failures").count()).isGreaterThanOrEqualTo(3.0);

        // Verify DTO JSON field naming
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        TrackingSnapshotResponse snapshot = new TrackingSnapshotResponse(
                orderId + ":1",
                1L,
                orderId,
                OrderStatus.PICKED_UP,
                new TrackedRiderDto(riderId, 19.88, 75.34, true, NOW),
                TrackingEtaDto.available(7, 3.2, NOW),
                "LATEST_SNAPSHOT",
                NOW
        );
        JsonNode json = mapper.readTree(mapper.writeValueAsString(snapshot));
        assertThat(json.path("order_id").asText()).isEqualTo(orderId.toString());
        assertThat(json.path("order_status").asText()).isEqualTo("PICKED_UP");
        assertThat(json.path("rider").path("location_updated_at").asText()).isEqualTo("2026-12-25T12:00:00Z");
        assertThat(json.path("eta").path("is_estimate").asBoolean()).isTrue();
        assertThat(json.path("eta").path("minutes").asInt()).isEqualTo(7);
    }

    @Test
    void shouldAdjustEtaDeterministicallyForTwoBatchedOrders() {
        UUID riderId = UUID.randomUUID();
        Instant t1 = NOW.minusSeconds(120);
        Instant t2 = NOW.minusSeconds(60);

        // Same restaurant (19.8762, 75.3433); rider at restaurant.
        // Order A drop is ~1 km north (19.8852), Order B drop is ~2 km north (19.8942).
        TrackedOrderState orderA = new TrackedOrderState(
                UUID.randomUUID(), OrderStatus.READY, riderId,
                19.8762, 75.3433, 19.8852, 75.3433, t1
        );
        TrackedOrderState orderB = new TrackedOrderState(
                UUID.randomUUID(), OrderStatus.READY, riderId,
                19.8762, 75.3433, 19.8942, 75.3433, t2
        );
        RiderLocationSnapshot atRest = new RiderLocationSnapshot(
                riderId, 19.8762, 75.3433, NOW.minusSeconds(2), RiderAvailabilityStatus.BUSY, true
        );

        TrackingEtaDto etaA = etaService.calculateEta(orderA, java.util.List.of(orderB), atRest, NOW);
        TrackingEtaDto etaB = etaService.calculateEta(orderB, java.util.List.of(orderA), atRest, NOW);

        // Same restaurant adds pickup buffer once; Order A is dropped first (~1 km), Order B adds A->B leg (~2 km total).
        assertThat(etaA.available()).isTrue();
        assertThat(etaB.available()).isTrue();
        assertThat(etaA.distanceKm()).isCloseTo(1.0, Offset.offset(0.05));
        assertThat(etaB.distanceKm()).isCloseTo(2.0, Offset.offset(0.05));
        assertThat(etaB.minutes()).isGreaterThan(etaA.minutes());

        // Different restaurants ~0.88 km apart and off-axis (both READY): adds extra pickup hop and pickup buffer.
        TrackedOrderState otherRestB = new TrackedOrderState(
                UUID.randomUUID(), OrderStatus.READY, riderId,
                19.8820, 75.3490, 19.8942, 75.3433, t2
        );
        TrackingEtaDto singleA = etaService.calculateEta(orderA, atRest, NOW);
        TrackingEtaDto multiRestA = etaService.calculateEta(orderA, java.util.List.of(otherRestB), atRest, NOW);
        assertThat(multiRestA.minutes()).isGreaterThan(singleA.minutes());
        assertThat(multiRestA.distanceKm()).isGreaterThan(singleA.distanceKm());
    }
}
