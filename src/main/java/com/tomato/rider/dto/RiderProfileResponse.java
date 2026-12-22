package com.tomato.rider.dto;

import com.tomato.rider.entity.Rider;
import com.tomato.user.dto.UserResponse;
import java.time.Instant;
import java.util.UUID;

public record RiderProfileResponse(
        UUID riderId,
        Integer capacity,
        boolean active,
        UserResponse user,
        Instant createdAt
) {
    public static RiderProfileResponse from(Rider rider) {
        return new RiderProfileResponse(
                rider.getId(),
                rider.getCapacity(),
                rider.isActive(),
                UserResponse.from(rider.getUser()),
                rider.getCreatedAt()
        );
    }
}
