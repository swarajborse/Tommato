package com.tomato.tracking.dto;

import java.time.Instant;

public record HeartbeatTrackingPayload(
        Instant timestamp
) {
}
