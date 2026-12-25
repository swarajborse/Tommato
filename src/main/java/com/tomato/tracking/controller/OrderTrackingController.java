package com.tomato.tracking.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.tracking.service.OrderTrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(
        name = "Order Tracking",
        description = "Real-time Server-Sent Events (SSE) order tracking, live rider location updates, and ETA estimates"
)
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class OrderTrackingController {

    private final OrderTrackingService orderTrackingService;

    public OrderTrackingController(OrderTrackingService orderTrackingService) {
        this.orderTrackingService = orderTrackingService;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Subscribe to real-time SSE tracking stream for an order",
            description = "Owning CUSTOMER, owning RESTAURANT, or ADMIN only (RIDER forbidden). "
                    + "Delivers an initial committed snapshot followed by live order_status, rider_assigned, "
                    + "rider_location, eta_update, order_delivered, order_cancelled, and heartbeat events. "
                    + "Reconnects with Last-Event-ID recover from the latest snapshot rather than full historical event replay."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "SSE tracking stream opened with initial committed snapshot",
                    content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE)
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role forbidden (e.g., RIDER)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Order not found or not owned by caller",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "Tracking SSE connection capacity exceeded",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public SseEmitter trackOrder(
            @PathVariable("id") UUID orderId,
            @Parameter(description = "Optional SSE Last-Event-ID header used to preserve monotonic event ordering on reconnect")
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return orderTrackingService.openTrackingStream(orderId, lastEventId, principal);
    }
}
