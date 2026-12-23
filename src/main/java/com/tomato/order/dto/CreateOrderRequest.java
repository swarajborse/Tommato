package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

@Schema(description = "Order creation request; totals are always computed server-side")
public record CreateOrderRequest(
        @Schema(example = "550e8400-e29b-41d4-a716-446655440000")
        @JsonProperty("restaurant_id")
        @JsonAlias("restaurantId")
        @NotNull(message = "Restaurant ID is required")
        UUID restaurantId,

        @NotEmpty(message = "Order must contain at least one item")
        @Size(min = 1, max = 50, message = "Order cannot contain more than 50 line items")
        @Valid
        List<CreateOrderItemRequest> items,

        @Schema(example = "Sample delivery address")
        @JsonProperty("delivery_address")
        @JsonAlias("deliveryAddress")
        @NotBlank(message = "Delivery address must not be blank")
        @Size(min = 5, max = 500, message = "Delivery address must be between 5 and 500 characters")
        String deliveryAddress,

        @Schema(example = "19.8762")
        @JsonProperty("delivery_latitude")
        @JsonAlias("deliveryLatitude")
        @NotNull(message = "Delivery latitude is required")
        @DecimalMin(value = "-90.0", message = "Delivery latitude must be >= -90.0")
        @DecimalMax(value = "90.0", message = "Delivery latitude must be <= 90.0")
        Double deliveryLatitude,

        @Schema(example = "75.3433")
        @JsonProperty("delivery_longitude")
        @JsonAlias("deliveryLongitude")
        @NotNull(message = "Delivery longitude is required")
        @DecimalMin(value = "-180.0", message = "Delivery longitude must be >= -180.0")
        @DecimalMax(value = "180.0", message = "Delivery longitude must be <= 180.0")
        Double deliveryLongitude,

        @Schema(description = "ISO-4217 3-letter currency code; defaults to INR", example = "INR")
        @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter uppercase ISO code")
        String currency
) {
}
