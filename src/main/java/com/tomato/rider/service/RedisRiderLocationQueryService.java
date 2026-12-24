package com.tomato.rider.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RedisRiderLocationQueryService implements RiderLocationQueryService {

    private static final int DEFAULT_NEARBY_LIMIT = 50;
    private static final int MAX_NEARBY_LIMIT = 200;

    private final RiderLocationStore locationStore;
    private final RiderRepository riderRepository;
    private final RiderLocationProperties properties;
    private final Clock clock;

    public RedisRiderLocationQueryService(
            RiderLocationStore locationStore,
            RiderRepository riderRepository,
            RiderLocationProperties properties,
            Clock clock
    ) {
        this.locationStore = locationStore;
        this.riderRepository = riderRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public Optional<RiderLocationSnapshot> getLatestLocation(UUID riderId) {
        Rider rider = riderRepository.findWithUserById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("Rider not found"));

        Optional<RiderLocationStore.GeoCoordinate> geoOpt = locationStore.getLocation(riderId);
        if (geoOpt.isEmpty()) {
            return Optional.empty();
        }
        Optional<Instant> lastSeenOpt = locationStore.getLastSeen(riderId);
        Optional<RiderAvailabilityStatus> redisStatusOpt = locationStore.getAvailability(riderId);

        Instant now = Instant.now(clock);
        Instant cutoff = now.minusSeconds(properties.maxAgeSeconds());
        boolean fresh = lastSeenOpt.isPresent() && lastSeenOpt.get().isAfter(cutoff);
        boolean active = rider.isActive() && rider.getUser().isActive();

        RiderAvailabilityStatus effectiveStatus;
        if (!active || !fresh) {
            effectiveStatus = RiderAvailabilityStatus.OFFLINE;
        } else {
            effectiveStatus = redisStatusOpt.orElse(rider.getAvailabilityStatus());
        }

        boolean online = active && fresh && effectiveStatus != RiderAvailabilityStatus.OFFLINE;
        RiderLocationStore.GeoCoordinate geo = geoOpt.get();
        return Optional.of(new RiderLocationSnapshot(
                riderId,
                geo.latitude(),
                geo.longitude(),
                lastSeenOpt.orElse(null),
                effectiveStatus,
                online
        ));
    }

    @Override
    public boolean isRiderOnline(UUID riderId) {
        Rider rider = riderRepository.findWithUserById(riderId).orElse(null);
        if (rider == null || !rider.isActive() || !rider.getUser().isActive()) {
            return false;
        }
        Optional<Instant> lastSeenOpt = locationStore.getLastSeen(riderId);
        Instant cutoff = Instant.now(clock).minusSeconds(properties.maxAgeSeconds());
        if (lastSeenOpt.isEmpty() || !lastSeenOpt.get().isAfter(cutoff)) {
            return false;
        }
        Optional<RiderAvailabilityStatus> statusOpt = locationStore.getAvailability(riderId);
        return statusOpt.isPresent() && statusOpt.get() != RiderAvailabilityStatus.OFFLINE;
    }

    @Override
    public List<NearbyRiderCandidate> findNearbyAvailableRiders(double latitude, double longitude) {
        return findNearbyAvailableRiders(latitude, longitude, properties.searchRadiusKm(), DEFAULT_NEARBY_LIMIT);
    }

    @Override
    @Transactional(readOnly = true)
    public List<NearbyRiderCandidate> findNearbyAvailableRiders(
            double latitude,
            double longitude,
            double radiusKm,
            int limit
    ) {
        validateSearchParams(latitude, longitude, radiusKm, limit);

        int cappedLimit = Math.min(limit, MAX_NEARBY_LIMIT);
        int geoFetchLimit = Math.min(Math.max(cappedLimit * 3, 50), 500);

        // Stage 1: Spatial query via Redis GEO + batch Redis freshness/status filtering.
        List<RiderLocationStore.NearbyGeoMatch> geoMatches =
                locationStore.findNearby(latitude, longitude, radiusKm, geoFetchLimit);
        if (geoMatches.isEmpty()) {
            return List.of();
        }

        List<UUID> matchedIds = geoMatches.stream()
                .map(RiderLocationStore.NearbyGeoMatch::riderId)
                .toList();

        Map<UUID, Instant> lastSeenMap = locationStore.getLastSeenBatch(matchedIds);
        Map<UUID, RiderAvailabilityStatus> availabilityMap = locationStore.getAvailabilityBatch(matchedIds);
        Instant cutoff = Instant.now(clock).minusSeconds(properties.maxAgeSeconds());

        List<RiderLocationStore.NearbyGeoMatch> freshRedisCandidates = new ArrayList<>();
        List<UUID> freshCandidateIds = new ArrayList<>();
        for (RiderLocationStore.NearbyGeoMatch match : geoMatches) {
            Instant lastSeen = lastSeenMap.get(match.riderId());
            RiderAvailabilityStatus redisStatus = availabilityMap.get(match.riderId());
            if (lastSeen != null && lastSeen.isAfter(cutoff) && redisStatus == RiderAvailabilityStatus.AVAILABLE) {
                freshRedisCandidates.add(match);
                freshCandidateIds.add(match.riderId());
            }
        }
        if (freshCandidateIds.isEmpty()) {
            return List.of();
        }

        // Stage 2: Targeted indexed lookup only for Redis-fresh nearby riders (zero full-table scan).
        Map<UUID, Rider> ridersById = new HashMap<>();
        for (Rider rider : riderRepository.findWithUserByIdIn(freshCandidateIds)) {
            ridersById.put(rider.getId(), rider);
        }

        List<NearbyRiderCandidate> candidates = new ArrayList<>();
        for (RiderLocationStore.NearbyGeoMatch match : freshRedisCandidates) {
            Rider rider = ridersById.get(match.riderId());
            if (rider == null || !isDispatchEligibleDurableState(rider)) {
                continue;
            }
            int assigned = rider.getAssignedOrderCount() != null ? rider.getAssignedOrderCount() : 0;
            int capacity = rider.getCapacity();
            candidates.add(new NearbyRiderCandidate(
                    rider.getId(),
                    rider.getUser().getId(),
                    rider.getUser().getName(),
                    match.latitude(),
                    match.longitude(),
                    match.distanceKm(),
                    lastSeenMap.get(rider.getId()),
                    capacity,
                    assigned,
                    capacity - assigned,
                    RiderAvailabilityStatus.AVAILABLE
            ));
            if (candidates.size() >= cappedLimit) {
                break;
            }
        }
        return candidates;
    }

    private boolean isDispatchEligibleDurableState(Rider rider) {
        return rider.isActive()
                && rider.getUser().isActive()
                && rider.isOperationallyAvailable()
                && rider.getAvailabilityStatus() == RiderAvailabilityStatus.AVAILABLE
                && rider.hasRemainingCapacity();
    }

    private void validateSearchParams(double latitude, double longitude, double radiusKm, int limit) {
        if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new BadRequestException("Latitude must be finite and between -90 and 90");
        }
        if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new BadRequestException("Longitude must be finite and between -180 and 180");
        }
        if (!Double.isFinite(radiusKm) || radiusKm <= 0.0 || radiusKm > 500.0) {
            throw new BadRequestException("Search radius must be positive and <= 500 km");
        }
        if (limit <= 0) {
            throw new BadRequestException("Result limit must be positive");
        }
    }
}
