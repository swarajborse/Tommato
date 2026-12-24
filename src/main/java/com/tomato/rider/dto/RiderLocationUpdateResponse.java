package com.tomato.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import java.time.Instant;
import java.util.UUID;

public record RiderLocationUpdateResponse(
        @JsonProperty("rider_id") UUID riderId,
        RiderAvailabilityStatus status,
        @JsonProperty("location_updated") boolean locationUpdated,
        @JsonProperty("last_seen") Instant lastSeen
) {
}
