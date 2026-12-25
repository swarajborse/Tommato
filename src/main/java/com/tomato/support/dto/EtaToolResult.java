package com.tomato.support.dto;

import java.time.Instant;

public record EtaToolResult(
        boolean available,
        Integer minutes,
        Double distanceKm,
        boolean isEstimate,
        Instant calculatedAt,
        boolean basedOnFreshLocation,
        String reason
) {
}
