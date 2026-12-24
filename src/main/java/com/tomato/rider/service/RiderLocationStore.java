package com.tomato.rider.service;

import com.tomato.rider.enums.RiderAvailabilityStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Low-level spatial and heartbeat storage abstraction for live rider coordinates.
 * Backed by Redis 7 GEO + ZSET + HASH in production without persisting 5-second pings to PostgreSQL.
 */
public interface RiderLocationStore {

    void upsertLocation(
            UUID riderId,
            double latitude,
            double longitude,
            Instant lastSeenAt,
            RiderAvailabilityStatus status
    );

    Optional<GeoCoordinate> getLocation(UUID riderId);

    Optional<Instant> getLastSeen(UUID riderId);

    Optional<RiderAvailabilityStatus> getAvailability(UUID riderId);

    Map<UUID, Instant> getLastSeenBatch(Collection<UUID> riderIds);

    Map<UUID, RiderAvailabilityStatus> getAvailabilityBatch(Collection<UUID> riderIds);

    List<NearbyGeoMatch> findNearby(double latitude, double longitude, double radiusKm, int limit);

    List<UUID> sweepExpiredRiders(Instant cutoffExclusive);

    void markOfflineAndEvict(UUID riderId);

    void updateAvailabilityOnly(UUID riderId, RiderAvailabilityStatus status);

    record GeoCoordinate(double latitude, double longitude) {
    }

    record NearbyGeoMatch(UUID riderId, double latitude, double longitude, double distanceKm) {
    }
}
