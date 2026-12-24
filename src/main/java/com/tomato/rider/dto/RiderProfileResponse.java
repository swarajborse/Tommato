package com.tomato.rider.dto;

import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.user.dto.UserResponse;
import java.time.Instant;
import java.util.UUID;

public record RiderProfileResponse(
        UUID riderId,
        Integer capacity,
        Integer assignedOrderCount,
        RiderAvailabilityStatus availabilityStatus,
        boolean operationallyAvailable,
        boolean active,
        Instant lastSeenAt,
        UserResponse user,
        Instant createdAt,
        Instant updatedAt
) {
    public static RiderProfileResponse from(Rider rider) {
        return new RiderProfileResponse(
                rider.getId(),
                rider.getCapacity(),
                rider.getAssignedOrderCount(),
                rider.getAvailabilityStatus(),
                rider.isOperationallyAvailable(),
                rider.isActive(),
                rider.getLastSeenAt(),
                UserResponse.from(rider.getUser()),
                rider.getCreatedAt(),
                rider.getUpdatedAt()
        );
    }
}
