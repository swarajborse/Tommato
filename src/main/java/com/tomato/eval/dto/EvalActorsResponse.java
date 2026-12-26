package com.tomato.eval.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.UUID;

public record EvalActorsResponse(
        List<EvalRiderDto> riders,
        List<EvalRestaurantDto> restaurants,
        List<EvalCustomerDto> customers
) {
    public record EvalRiderDto(
            UUID id,
            @JsonProperty("user_id") UUID userId,
            String token,
            int capacity,
            double lat,
            double lng
    ) {
    }

    public record EvalRestaurantDto(
            UUID id,
            @JsonProperty("user_id") UUID userId,
            String token,
            String name,
            double lat,
            double lng
    ) {
    }

    public record EvalCustomerDto(
            UUID id,
            @JsonProperty("user_id") UUID userId,
            String token
    ) {
    }
}
