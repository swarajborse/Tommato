package com.tomato.rider.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;

@Schema(description = "Rider GPS heartbeat update payload (server receive time is authoritative)")
public record RiderLocationUpdateRequest(
        @Schema(example = "19.8762")
        @JsonProperty("lat")
        @JsonAlias("latitude")
        @NotNull(message = "Latitude is required")
        @DecimalMin(value = "-90.0", message = "Latitude must be >= -90.0")
        @DecimalMax(value = "90.0", message = "Latitude must be <= 90.0")
        Double lat,

        @Schema(example = "75.3433")
        @JsonProperty("lng")
        @JsonAlias("longitude")
        @NotNull(message = "Longitude is required")
        @DecimalMin(value = "-180.0", message = "Longitude must be >= -180.0")
        @DecimalMax(value = "180.0", message = "Longitude must be <= 180.0")
        Double lng,

        @Schema(description = "Optional GPS accuracy in meters (must be positive when provided)", example = "8.5")
        @Positive(message = "Accuracy must be positive")
        Double accuracy,

        @Schema(description = "Optional client-reported timestamp (not used for online freshness)", example = "2026-12-24T12:00:00Z")
        Instant timestamp
) {
}
