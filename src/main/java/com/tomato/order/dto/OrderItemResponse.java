package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.UUID;

public record OrderItemResponse(
        UUID id,
        @JsonProperty("item_name") String itemName,
        Integer quantity,
        @JsonProperty("unit_price") BigDecimal unitPrice,
        BigDecimal subtotal
) {
}
