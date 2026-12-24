package com.tomato.rider.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.RiderEligibilityResult;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultRiderDispatchEligibilityService implements RiderDispatchEligibilityService {

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final RiderLocationProperties properties;
    private final Clock clock;

    public DefaultRiderDispatchEligibilityService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderLocationProperties properties,
            Clock clock
    ) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isEligibleForDispatch(UUID riderId) {
        return checkDispatchEligibility(riderId).eligible();
    }

    @Override
    @Transactional(readOnly = true)
    public RiderEligibilityResult checkDispatchEligibility(UUID riderId) {
        Rider rider = riderRepository.findWithUserById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("Rider not found"));

        int capacity = rider.getCapacity();
        int assigned = rider.getAssignedOrderCount() != null ? rider.getAssignedOrderCount() : 0;
        int remaining = Math.max(0, capacity - assigned);

        Optional<Instant> lastSeenOpt = locationStore.getLastSeen(riderId);
        Optional<RiderAvailabilityStatus> redisStatusOpt = locationStore.getAvailability(riderId);

        Instant now = Instant.now(clock);
        Instant cutoff = now.minusSeconds(properties.maxAgeSeconds());
        boolean fresh = lastSeenOpt.isPresent() && lastSeenOpt.get().isAfter(cutoff);

        RiderAvailabilityStatus effectiveStatus = resolveEffectiveStatus(rider, redisStatusOpt, fresh);
        boolean online = rider.isActive()
                && rider.getUser().isActive()
                && fresh
                && effectiveStatus != RiderAvailabilityStatus.OFFLINE;

        if (!rider.isActive() || !rider.getUser().isActive()) {
            return new RiderEligibilityResult(
                    riderId, false, effectiveStatus, capacity, assigned, remaining, false,
                    lastSeenOpt.orElse(null), "Rider account is inactive"
            );
        }
        if (!rider.isOperationallyAvailable()) {
            return new RiderEligibilityResult(
                    riderId, false, effectiveStatus, capacity, assigned, remaining, online,
                    lastSeenOpt.orElse(null), "Rider is operationally unavailable"
            );
        }
        if (assigned >= capacity) {
            return new RiderEligibilityResult(
                    riderId, false, RiderAvailabilityStatus.BUSY, capacity, assigned, 0, online,
                    lastSeenOpt.orElse(null), "Rider has reached maximum order capacity"
            );
        }
        if (!fresh) {
            return new RiderEligibilityResult(
                    riderId, false, RiderAvailabilityStatus.OFFLINE, capacity, assigned, remaining, false,
                    lastSeenOpt.orElse(null), "Rider heartbeat is missing or expired"
            );
        }
        if (effectiveStatus != RiderAvailabilityStatus.AVAILABLE) {
            return new RiderEligibilityResult(
                    riderId, false, effectiveStatus, capacity, assigned, remaining, online,
                    lastSeenOpt.orElse(null), "Rider status is " + effectiveStatus
            );
        }

        return new RiderEligibilityResult(
                riderId, true, RiderAvailabilityStatus.AVAILABLE, capacity, assigned, remaining, true,
                lastSeenOpt.get(), "Eligible for dispatch"
        );
    }

    private RiderAvailabilityStatus resolveEffectiveStatus(
            Rider rider,
            Optional<RiderAvailabilityStatus> redisStatusOpt,
            boolean fresh
    ) {
        if (!rider.isActive() || !rider.getUser().isActive() || !fresh) {
            return RiderAvailabilityStatus.OFFLINE;
        }
        if (!rider.isOperationallyAvailable()) {
            return rider.getAvailabilityStatus() == RiderAvailabilityStatus.BUSY
                    ? RiderAvailabilityStatus.BUSY
                    : RiderAvailabilityStatus.OFFLINE;
        }
        if (!rider.hasRemainingCapacity()) {
            return RiderAvailabilityStatus.BUSY;
        }
        return redisStatusOpt.orElse(rider.getAvailabilityStatus());
    }
}
