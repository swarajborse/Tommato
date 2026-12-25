package com.tomato.rider.service;

import com.tomato.common.event.RiderLocationUpdatedEvent;
import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.rider.dto.RiderLocationUpdateRequest;
import com.tomato.rider.dto.RiderLocationUpdateResponse;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.enums.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RiderLocationService {

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public RiderLocationService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            Clock clock,
            TransactionTemplate transactionTemplate,
            ApplicationEventPublisher eventPublisher
    ) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.clock = clock;
        this.transactionTemplate = transactionTemplate;
        this.eventPublisher = eventPublisher;
    }

    public RiderLocationUpdateResponse updateRiderLocation(
            UUID targetRiderId,
            RiderLocationUpdateRequest request,
            UserPrincipal principal
    ) {
        validateCoordinates(request);

        // Short read-only transaction: authorize and inspect durable state without holding DB locks during Redis I/O.
        AuthorizedRiderState authorized = transactionTemplate.execute(status -> {
            status.setRollbackOnly();
            return loadAndAuthorize(targetRiderId, principal);
        });
        if (authorized == null) {
            throw new IllegalStateException("Failed to authorize rider state");
        }

        Instant serverReceiveTime = Instant.now(clock);
        RiderAvailabilityStatus targetStatus = authorized.targetStatus();

        locationStore.upsertLocation(
                authorized.riderId(),
                request.lat(),
                request.lng(),
                serverReceiveTime,
                targetStatus
        );

        // Avoid high-frequency PostgreSQL writes: only sync durable availability status when state transitions.
        if (authorized.previousStatus() != targetStatus) {
            transactionTemplate.executeWithoutResult(tx -> syncTransition(authorized.riderId(), targetStatus, serverReceiveTime));
        }

        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(
                authorized.riderId(),
                request.lat(),
                request.lng(),
                serverReceiveTime
        ));

        return new RiderLocationUpdateResponse(
                authorized.riderId(),
                targetStatus,
                true,
                serverReceiveTime
        );
    }

    private AuthorizedRiderState loadAndAuthorize(UUID targetRiderId, UserPrincipal principal) {
        if (principal == null) {
            throw new ForbiddenOperationException("Authentication required to update rider location");
        }

        Rider rider;
        if (principal.getRole() == Role.RIDER) {
            rider = riderRepository.findWithUserByUserId(principal.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Rider profile not found"));
            if (!rider.getId().equals(targetRiderId)) {
                throw new ForbiddenOperationException("Riders are only permitted to update their own location");
            }
        } else if (principal.getRole() == Role.ADMIN) {
            rider = riderRepository.findWithUserById(targetRiderId)
                    .orElseThrow(() -> new ResourceNotFoundException("Rider not found"));
        } else {
            throw new ForbiddenOperationException("Only riders or administrators can update rider location");
        }

        if (!rider.isActive() || !rider.getUser().isActive()) {
            throw new ForbiddenOperationException("Inactive rider cannot update location");
        }

        RiderAvailabilityStatus targetStatus = resolveStatusForPing(rider);
        return new AuthorizedRiderState(rider.getId(), rider.getAvailabilityStatus(), targetStatus);
    }

    private RiderAvailabilityStatus resolveStatusForPing(Rider rider) {
        // Rule 3: an operationally unavailable rider never flips to AVAILABLE merely from sending pings.
        if (!rider.isOperationallyAvailable()) {
            return rider.getAvailabilityStatus() == RiderAvailabilityStatus.BUSY
                    ? RiderAvailabilityStatus.BUSY
                    : RiderAvailabilityStatus.OFFLINE;
        }
        if (!rider.hasRemainingCapacity()) {
            return RiderAvailabilityStatus.BUSY;
        }
        return RiderAvailabilityStatus.AVAILABLE;
    }

    private void syncTransition(UUID riderId, RiderAvailabilityStatus targetStatus, Instant updatedAt) {
        if (targetStatus == RiderAvailabilityStatus.AVAILABLE || targetStatus == RiderAvailabilityStatus.BUSY) {
            riderRepository.syncOnlineTransition(riderId, targetStatus, updatedAt);
        }
    }

    private void validateCoordinates(RiderLocationUpdateRequest request) {
        if (request == null || request.lat() == null || request.lng() == null) {
            throw new BadRequestException("Latitude and longitude are required");
        }
        if (!Double.isFinite(request.lat()) || request.lat() < -90.0 || request.lat() > 90.0) {
            throw new BadRequestException("Latitude must be finite and between -90 and 90");
        }
        if (!Double.isFinite(request.lng()) || request.lng() < -180.0 || request.lng() > 180.0) {
            throw new BadRequestException("Longitude must be finite and between -180 and 180");
        }
        if (request.accuracy() != null && (!Double.isFinite(request.accuracy()) || request.accuracy() <= 0.0)) {
            throw new BadRequestException("Accuracy must be finite and positive when provided");
        }
    }

    private record AuthorizedRiderState(
            UUID riderId,
            RiderAvailabilityStatus previousStatus,
            RiderAvailabilityStatus targetStatus
    ) {
    }
}
