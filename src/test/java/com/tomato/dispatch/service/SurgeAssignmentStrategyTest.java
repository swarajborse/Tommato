package com.tomato.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.dispatch.metrics.DispatchMetrics;
import com.tomato.order.repository.OrderRepository;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.service.RiderLocationQueryService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SurgeAssignmentStrategyTest {

    private static final Instant NOW = Instant.parse("2026-12-27T08:00:00Z");

    @Test
    void preservesExactDistanceOrderWhenSurgeDisabled() {
        OrderRepository orderRepo = mock(OrderRepository.class);
        RiderLocationQueryService locationQuery = mock(RiderLocationQueryService.class);
        DispatchProperties props = new DispatchProperties(
                5.0, 30L, 10, 1000L, 2000L, 30L,
                DispatchProperties.BatchingProperties.defaults(),
                new DispatchProperties.SurgeProperties(false, 1.5, 1.5, 0.75)
        );
        SurgeAssignmentStrategy strategy = new SurgeAssignmentStrategy(
                orderRepo, locationQuery, props, new DispatchMetrics(new SimpleMeterRegistry())
        );

        NearbyRiderCandidate c1 = candidate(UUID.randomUUID(), 0.4, 1);
        NearbyRiderCandidate c2 = candidate(UUID.randomUUID(), 0.9, 0);
        List<NearbyRiderCandidate> result = strategy.selectAndRankCandidates(
                19.8762, 75.3433, 5.0, List.of(c1, c2), 30
        );

        assertThat(result).containsExactly(c1, c2);
        verifyNoInteractions(orderRepo, locationQuery);
    }

    @Test
    void preservesDistanceOrderWhenDemandBelowThreshold() {
        OrderRepository orderRepo = mock(OrderRepository.class);
        RiderLocationQueryService locationQuery = mock(RiderLocationQueryService.class);
        DispatchProperties props = new DispatchProperties(
                5.0, 30L, 10, 1000L, 2000L, 30L,
                DispatchProperties.BatchingProperties.defaults(),
                new DispatchProperties.SurgeProperties(true, 1.5, 1.5, 0.75)
        );
        SurgeAssignmentStrategy strategy = new SurgeAssignmentStrategy(
                orderRepo, locationQuery, props, new DispatchMetrics(new SimpleMeterRegistry())
        );

        NearbyRiderCandidate c1 = candidate(UUID.randomUUID(), 0.4, 1);
        NearbyRiderCandidate c2 = candidate(UUID.randomUUID(), 0.9, 0);
        when(orderRepo.countUnassignedReadyOrdersInBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(2L); // ratio = 2/2 = 1.0 < 1.5

        List<NearbyRiderCandidate> result = strategy.selectAndRankCandidates(
                19.8762, 75.3433, 5.0, List.of(c1, c2), 30
        );

        assertThat(result).containsExactly(c1, c2);
        verify(locationQuery, never()).findNearbyAvailableRiders(anyDouble(), anyDouble(), anyDouble(), anyInt());
    }

    @Test
    void ranksIdleRiderAheadOfLoadedRiderAndExpandsRadiusDuringSurge() {
        OrderRepository orderRepo = mock(OrderRepository.class);
        RiderLocationQueryService locationQuery = mock(RiderLocationQueryService.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DispatchProperties props = new DispatchProperties(
                2.0, 30L, 10, 1000L, 2000L, 30L,
                DispatchProperties.BatchingProperties.defaults(),
                new DispatchProperties.SurgeProperties(true, 1.5, 1.5, 0.75)
        );
        SurgeAssignmentStrategy strategy = new SurgeAssignmentStrategy(
                orderRepo, locationQuery, props, new DispatchMetrics(registry)
        );

        NearbyRiderCandidate loadedCloser = candidate(UUID.randomUUID(), 0.5, 1); // score 0.5 + 0.75 = 1.25
        NearbyRiderCandidate idleFarther = candidate(UUID.randomUUID(), 0.9, 0);  // score 0.9 + 0.00 = 0.90
        when(orderRepo.countUnassignedReadyOrdersInBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(4L); // ratio = 4/2 = 2.0 >= 1.5 -> expands to min(3.0, 4.0) = 3.0 km
        when(locationQuery.findNearbyAvailableRiders(19.8762, 75.3433, 3.0, 30))
                .thenReturn(List.of(loadedCloser, idleFarther));

        List<NearbyRiderCandidate> result = strategy.selectAndRankCandidates(
                19.8762, 75.3433, 2.0, List.of(loadedCloser, idleFarther), 30
        );

        assertThat(result).containsExactly(idleFarther, loadedCloser);
        assertThat(registry.counter("tomato.dispatch.surge.activations").count()).isEqualTo(1.0);
    }

    @Test
    void fallsBackToBaselineWhenDemandQueryFails() {
        OrderRepository orderRepo = mock(OrderRepository.class);
        RiderLocationQueryService locationQuery = mock(RiderLocationQueryService.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DispatchProperties props = new DispatchProperties(
                5.0, 30L, 10, 1000L, 2000L, 30L,
                DispatchProperties.BatchingProperties.defaults(),
                new DispatchProperties.SurgeProperties(true, 1.5, 1.5, 0.75)
        );
        SurgeAssignmentStrategy strategy = new SurgeAssignmentStrategy(
                orderRepo, locationQuery, props, new DispatchMetrics(registry)
        );

        NearbyRiderCandidate c1 = candidate(UUID.randomUUID(), 0.5, 1);
        NearbyRiderCandidate c2 = candidate(UUID.randomUUID(), 0.9, 0);
        when(orderRepo.countUnassignedReadyOrdersInBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenThrow(new RuntimeException("DB timeout"));

        List<NearbyRiderCandidate> result = strategy.selectAndRankCandidates(
                19.8762, 75.3433, 5.0, List.of(c1, c2), 30
        );

        assertThat(result).containsExactly(c1, c2);
        assertThat(registry.counter("tomato.dispatch.surge.fallbacks").count()).isEqualTo(1.0);
    }

    @Test
    void expandsRadiusWhenSupplyIsZeroAndDemandIsPositive() {
        OrderRepository orderRepo = mock(OrderRepository.class);
        RiderLocationQueryService locationQuery = mock(RiderLocationQueryService.class);
        DispatchProperties props = new DispatchProperties(
                2.0, 30L, 10, 1000L, 2000L, 30L,
                DispatchProperties.BatchingProperties.defaults(),
                new DispatchProperties.SurgeProperties(true, 1.5, 1.5, 0.75)
        );
        SurgeAssignmentStrategy strategy = new SurgeAssignmentStrategy(
                orderRepo, locationQuery, props, new DispatchMetrics(new SimpleMeterRegistry())
        );

        NearbyRiderCandidate distant = candidate(UUID.randomUUID(), 2.6, 0);
        when(orderRepo.countUnassignedReadyOrdersInBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(2L);
        when(locationQuery.findNearbyAvailableRiders(19.8762, 75.3433, 3.0, 30))
                .thenReturn(List.of(distant));

        List<NearbyRiderCandidate> result = strategy.selectAndRankCandidates(
                19.8762, 75.3433, 2.0, List.of(), 30
        );

        assertThat(result).containsExactly(distant);
    }

    private NearbyRiderCandidate candidate(UUID riderId, double distKm, int assigned) {
        return new NearbyRiderCandidate(
                riderId, UUID.randomUUID(), "Rider", 19.876, 75.343, distKm, NOW,
                2, assigned, 2 - assigned, RiderAvailabilityStatus.AVAILABLE
        );
    }
}
