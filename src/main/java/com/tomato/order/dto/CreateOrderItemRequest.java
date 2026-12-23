package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

@Schema(description = "Provisional client-supplied order item snapshot (catalogue price validation arrives with menu integration)")
public record CreateOrderItemRequest(
        @Schema(example = "Paneer Pizza")
        @JsonProperty("item_name")
        @JsonAlias("itemName")
        @NotBlank(message = "Item name must not be blank")
        @Size(min = 1, max = 150, message = "Item name must be between 1 and 150 characters")
        String itemName,

        @Schema(example = "2")
        @NotNull(message = "Item quantity is required")
        @Min(value = 1, message = "Item quantity must be at least 1")
        @Max(value = 20, message = "Item quantity must not exceed 20")
        Integer quantity,

        @Schema(example = "250.00")
        @JsonProperty("unit_price")
        @JsonAlias("unitPrice")
        @NotNull(message = "Unit price is required")
        @DecimalMin(value = "0.01", message = "Unit price must be greater than 0")
        @DecimalMax(value = "100000.00", message = "Unit price must not exceed 100000.00")
        @Digits(integer = 10, fraction = 2, message = "Unit price must have at most 2 decimal places")
        BigDecimal unitPrice
) {
}
