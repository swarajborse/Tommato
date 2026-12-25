package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

public record TrackedRiderDto(
        UUID id,
        Double lat,
        Double lng,
        @JsonProperty("location_available") boolean locationAvailable,
        @JsonProperty("location_updated_at") Instant locationUpdatedAt
) {
}
