package com.tomato.rider.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.RiderProfileResponse;
import com.tomato.rider.dto.UpdateRiderAvailabilityRequest;
import com.tomato.rider.dto.UpdateRiderCapacityRequest;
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
public class RiderService {

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final RiderLocationProperties locationProperties;
    private final Clock clock;

    public RiderService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            RiderLocationProperties locationProperties,
            Clock clock
    ) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.locationProperties = locationProperties;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public RiderProfileResponse getProfileByUserId(UUID userId) {
        Rider rider = findByUserIdOrThrow(userId);
        return RiderProfileResponse.from(rider);
    }

    @Transactional
    public RiderProfileResponse updateCapacity(UUID userId, UpdateRiderCapacityRequest request) {
        Rider rider = findByUserIdOrThrow(userId);
        int assigned = rider.getAssignedOrderCount() != null ? rider.getAssignedOrderCount() : 0;
        if (request.capacity() < assigned) {
            throw new BadRequestException("Rider capacity cannot be less than assigned order count (" + assigned + ")");
        }
        rider.setCapacity(request.capacity());
        return RiderProfileResponse.from(riderRepository.saveAndFlush(rider));
    }

    @Transactional
    public RiderProfileResponse updateOperationalAvailability(UUID userId, UpdateRiderAvailabilityRequest request) {
        Rider rider = findByUserIdOrThrow(userId);
        if (!rider.isActive() || !rider.getUser().isActive()) {
            throw new ForbiddenOperationException("Inactive rider cannot modify availability");
        }

        RiderAvailabilityStatus requested = request.status();
        if (requested == RiderAvailabilityStatus.OFFLINE) {
            rider.setOperationallyAvailable(false);
            rider.setAvailabilityStatus(RiderAvailabilityStatus.OFFLINE);
            Rider saved = riderRepository.saveAndFlush(rider);
            locationStore.markOfflineAndEvict(saved.getId());
            return RiderProfileResponse.from(saved);
        }

        if (requested == RiderAvailabilityStatus.BUSY) {
            rider.setOperationallyAvailable(false);
            rider.setAvailabilityStatus(RiderAvailabilityStatus.BUSY);
            Rider saved = riderRepository.saveAndFlush(rider);
            locationStore.updateAvailabilityOnly(saved.getId(), RiderAvailabilityStatus.BUSY);
            return RiderProfileResponse.from(saved);
        }

        if (!rider.hasRemainingCapacity()) {
            throw new BadRequestException("Rider at full capacity cannot become AVAILABLE");
        }
        rider.setOperationallyAvailable(true);

        Instant now = Instant.now(clock);
        Instant cutoff = now.minusSeconds(locationProperties.maxAgeSeconds());
        Optional<Instant> lastSeen = locationStore.getLastSeen(rider.getId());
        if (lastSeen.isPresent() && !lastSeen.get().isBefore(cutoff)) {
            rider.setAvailabilityStatus(RiderAvailabilityStatus.AVAILABLE);
            locationStore.updateAvailabilityOnly(rider.getId(), RiderAvailabilityStatus.AVAILABLE);
        } else {
            // Rule 1 & 2: operational availability alone does not mark a rider online without a fresh heartbeat.
            rider.setAvailabilityStatus(RiderAvailabilityStatus.OFFLINE);
        }
        return RiderProfileResponse.from(riderRepository.saveAndFlush(rider));
    }

    private Rider findByUserIdOrThrow(UUID userId) {
        return riderRepository.findWithUserByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Rider profile not found"));
    }
}
