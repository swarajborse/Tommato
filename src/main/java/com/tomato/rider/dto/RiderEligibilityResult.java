package com.tomato.rider.dto;

import com.tomato.rider.enums.RiderAvailabilityStatus;
import java.time.Instant;
import java.util.UUID;

public record RiderEligibilityResult(
        UUID riderId,
        boolean eligible,
        RiderAvailabilityStatus status,
        int capacity,
        int assignedOrderCount,
        int remainingCapacity,
        boolean online,
        Instant lastSeenAt,
        String reason
) {
}
