package com.tomato.rider.dto;

import com.tomato.rider.enums.RiderAvailabilityStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Update operational availability status for the authenticated rider")
public record UpdateRiderAvailabilityRequest(
        @Schema(example = "AVAILABLE", allowableValues = {"AVAILABLE", "BUSY", "OFFLINE"})
        @NotNull(message = "Availability status is required")
        RiderAvailabilityStatus status
) {
}
