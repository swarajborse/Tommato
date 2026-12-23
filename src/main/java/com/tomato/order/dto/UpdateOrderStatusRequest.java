package com.tomato.order.dto;

import com.tomato.order.enums.OrderStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "Request to transition an order to a new lifecycle status")
public record UpdateOrderStatusRequest(
        @Schema(example = "ACCEPTED")
        @NotNull(message = "Target order status is required")
        OrderStatus status,

        @Schema(example = "Restaurant accepted the order")
        @Size(max = 500, message = "Reason must not exceed 500 characters")
        String reason
) {
}
