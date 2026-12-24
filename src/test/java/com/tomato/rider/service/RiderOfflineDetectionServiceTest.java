package com.tomato.rider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RiderOfflineDetectionServiceTest {

    private final RiderLocationStore locationStore = mock(RiderLocationStore.class);
    private final RiderRepository riderRepository = mock(RiderRepository.class);
    private final RiderLocationProperties properties = new RiderLocationProperties(
            60L, 60L, 5.0, 10000L, "tomato:riders:geo", "tomato:riders:last_seen", "tomato:riders:availability"
    );

    @Test
    void shouldSkipPostgresUpdateWhenNoRidersExpired() {
        Instant now = Instant.parse("2026-12-24T12:01:00Z");
        RiderOfflineDetectionService service = new RiderOfflineDetectionService(
                locationStore, riderRepository, properties, Clock.fixed(now, ZoneOffset.UTC)
        );
        when(locationStore.sweepExpiredRiders(Instant.parse("2026-12-24T12:00:00Z"))).thenReturn(List.of());

        List<UUID> expired = service.detectAndMarkOfflineRiders();

        assertThat(expired).isEmpty();
        verify(locationStore).sweepExpiredRiders(Instant.parse("2026-12-24T12:00:00Z"));
        verify(riderRepository, never()).markRidersOfflineBatch(any(), any());
    }

    @Test
    void shouldBatchMarkExpiredRidersOfflineInPostgres() {
        Instant now = Instant.parse("2026-12-24T12:01:01Z");
        UUID r1 = UUID.randomUUID();
        UUID r2 = UUID.randomUUID();
        RiderOfflineDetectionService service = new RiderOfflineDetectionService(
                locationStore, riderRepository, properties, Clock.fixed(now, ZoneOffset.UTC)
        );
        when(locationStore.sweepExpiredRiders(Instant.parse("2026-12-24T12:00:01Z"))).thenReturn(List.of(r1, r2));
        when(riderRepository.markRidersOfflineBatch(List.of(r1, r2), now)).thenReturn(2);

        List<UUID> expired = service.detectAndMarkOfflineRiders();

        assertThat(expired).containsExactly(r1, r2);
        verify(riderRepository).markRidersOfflineBatch(List.of(r1, r2), now);
    }
}
