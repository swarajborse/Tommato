package com.tomato.eval.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Feature-flagged evaluation actor bootstrap request")
public record EvalActorsRequest(
        @Schema(example = "100")
        @NotNull(message = "riders count is required")
        @Min(value = 0, message = "riders count must be >= 0")
        Integer riders,

        @Schema(example = "10")
        @NotNull(message = "restaurants count is required")
        @Min(value = 0, message = "restaurants count must be >= 0")
        Integer restaurants,

        @Schema(example = "200")
        @NotNull(message = "customers count is required")
        @Min(value = 0, message = "customers count must be >= 0")
        Integer customers,

        @NotNull(message = "near coordinates are required")
        @Valid
        Coordinates near,

        @Schema(example = "2")
        @JsonProperty("rider_capacity")
        @JsonAlias("riderCapacity")
        @NotNull(message = "rider_capacity is required")
        @Min(value = 1, message = "rider_capacity must be >= 1")
        @Max(value = 50, message = "rider_capacity must be <= 50")
        Integer riderCapacity,

        @Schema(description = "Optional namespace isolating separate evaluation runs", example = "default")
        @Pattern(regexp = "^[a-z0-9_-]{1,32}$", message = "namespace must match ^[a-z0-9_-]{1,32}$")
        String namespace
) {
    public record Coordinates(
            @Schema(example = "19.8762")
            @NotNull(message = "lat is required")
            @DecimalMin(value = "-90.0", message = "lat must be >= -90.0")
            @DecimalMax(value = "90.0", message = "lat must be <= 90.0")
            Double lat,

            @Schema(example = "75.3433")
            @NotNull(message = "lng is required")
            @DecimalMin(value = "-180.0", message = "lng must be >= -180.0")
            @DecimalMax(value = "180.0", message = "lng must be <= 180.0")
            Double lng
    ) {
    }
}
