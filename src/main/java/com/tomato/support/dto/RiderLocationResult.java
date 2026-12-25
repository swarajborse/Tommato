package com.tomato.support.dto;

import java.time.Instant;
import java.util.UUID;

public record RiderLocationResult(
        boolean riderAssigned,
        UUID riderId,
        boolean online,
        Double latitude,
        Double longitude,
        Instant lastSeenAt,
        boolean redisUnavailable,
        String note
) {
}
