package com.tomato.support.dto;

import com.tomato.order.enums.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderTimelineResult(
        UUID orderId,
        Instant orderCreatedAt,
        List<TimelineEntry> entries,
        OrderStatus currentStatus,
        long secondsInCurrentStatus
) {
    public record TimelineEntry(
            OrderStatus previousStatus,
            OrderStatus newStatus,
            Instant changedAt,
            long secondsInPreviousStatus,
            String reason
    ) {
    }
}
