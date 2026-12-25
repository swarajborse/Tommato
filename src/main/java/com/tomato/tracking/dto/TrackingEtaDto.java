package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record TrackingEtaDto(
        boolean available,
        Integer minutes,
        @JsonProperty("distance_km") Double distanceKm,
        @JsonProperty("is_estimate") boolean isEstimate,
        @JsonProperty("calculated_at") Instant calculatedAt,
        String reason
) {
    public static TrackingEtaDto available(int minutes, double distanceKm, Instant calculatedAt) {
        return new TrackingEtaDto(true, minutes, distanceKm, true, calculatedAt, null);
    }

    public static TrackingEtaDto unavailable(Instant calculatedAt, String reason) {
        return new TrackingEtaDto(false, null, null, true, calculatedAt, reason);
    }
}
