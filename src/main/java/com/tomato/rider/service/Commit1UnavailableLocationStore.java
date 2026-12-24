package com.tomato.rider.service;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Component;

/**
 * Commit 1 bootstrap placeholder until Commit 2 wires the Redis 7 implementation.
 * Always reports 503 SERVICE_UNAVAILABLE rather than falling back to stale relational coordinates.
 */
@Component
@ConditionalOnMissingBean(value = RiderLocationStore.class, ignored = Commit1UnavailableLocationStore.class)
public class Commit1UnavailableLocationStore implements RiderLocationStore {

    private static final String MSG = "Redis rider location store is not configured yet";

    @Override
    public void upsertLocation(UUID riderId, double latitude, double longitude, Instant lastSeenAt, RiderAvailabilityStatus status) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public Optional<GeoCoordinate> getLocation(UUID riderId) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public Optional<Instant> getLastSeen(UUID riderId) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public Optional<RiderAvailabilityStatus> getAvailability(UUID riderId) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public Map<UUID, Instant> getLastSeenBatch(Collection<UUID> riderIds) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public Map<UUID, RiderAvailabilityStatus> getAvailabilityBatch(Collection<UUID> riderIds) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public List<NearbyGeoMatch> findNearby(double latitude, double longitude, double radiusKm, int limit) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public List<UUID> sweepExpiredRiders(Instant cutoffExclusive) {
        return List.of();
    }

    @Override
    public void markOfflineAndEvict(UUID riderId) {
        throw new ServiceUnavailableException(MSG);
    }

    @Override
    public void updateAvailabilityOnly(UUID riderId, RiderAvailabilityStatus status) {
        throw new ServiceUnavailableException(MSG);
    }
}
