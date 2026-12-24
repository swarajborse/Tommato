package com.tomato.rider.dto;

import com.tomato.rider.enums.RiderAvailabilityStatus;
import java.time.Instant;
import java.util.UUID;

public record RiderLocationSnapshot(
        UUID riderId,
        double latitude,
        double longitude,
        Instant lastSeenAt,
        RiderAvailabilityStatus status,
        boolean online
) {
}
