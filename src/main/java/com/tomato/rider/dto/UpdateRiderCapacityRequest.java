package com.tomato.rider.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record UpdateRiderCapacityRequest(
        @NotNull(message = "Capacity is required")
        @Positive(message = "Rider capacity must be positive")
        @Max(value = 50, message = "Rider capacity must not exceed 50")
        Integer capacity
) {
}
