package com.tomato.support.tool;

import com.tomato.order.dto.OrderStatusHistoryResponse;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.service.OrderService;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.dto.OrderTimelineResult;
import com.tomato.support.metrics.SupportMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class OrderTimelineTool {

    public static final String TOOL_NAME = "order_timeline";

    private final OrderService orderService;
    private final SupportMetrics metrics;
    private final Clock clock;

    public OrderTimelineTool(OrderService orderService, SupportMetrics metrics, Clock clock) {
        this.orderService = orderService;
        this.metrics = metrics;
        this.clock = clock;
    }

    public OrderTimelineResult execute(UUID authorizedOrderId, Instant orderCreatedAt, OrderStatus currentStatus, UserPrincipal principal) {
        if (authorizedOrderId == null || principal == null) {
            throw new IllegalArgumentException("Authorized order ID and caller principal are required");
        }
        metrics.recordToolCall(TOOL_NAME);
        List<OrderStatusHistoryResponse> history = orderService.getOrderHistory(authorizedOrderId, principal);

        List<OrderTimelineResult.TimelineEntry> entries = new ArrayList<>();
        Instant previousTime = orderCreatedAt;
        for (OrderStatusHistoryResponse row : history) {
            Instant changedAt = row.createdAt();
            long durationSec = (previousTime != null && changedAt != null && !changedAt.isBefore(previousTime))
                    ? Duration.between(previousTime, changedAt).toSeconds()
                    : 0L;
            entries.add(new OrderTimelineResult.TimelineEntry(
                    row.previousStatus(),
                    row.newStatus(),
                    changedAt,
                    durationSec,
                    row.reason()
            ));
            if (changedAt != null) {
                previousTime = changedAt;
            }
        }

        Instant now = Instant.now(clock);
        long secondsInCurrent = (previousTime != null && !now.isBefore(previousTime))
                ? Duration.between(previousTime, now).toSeconds()
                : 0L;

        return new OrderTimelineResult(
                authorizedOrderId,
                orderCreatedAt,
                entries,
                currentStatus,
                secondsInCurrent
        );
    }
}
