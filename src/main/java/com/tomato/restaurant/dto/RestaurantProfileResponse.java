package com.tomato.restaurant.dto;

import com.tomato.restaurant.entity.Restaurant;
import com.tomato.user.dto.UserResponse;
import java.time.Instant;
import java.util.UUID;

public record RestaurantProfileResponse(
        UUID restaurantId,
        String restaurantName,
        String address,
        Double latitude,
        Double longitude,
        boolean active,
        UserResponse owner,
        Instant createdAt
) {
    public static RestaurantProfileResponse from(Restaurant restaurant) {
        return new RestaurantProfileResponse(
                restaurant.getId(),
                restaurant.getName(),
                restaurant.getAddress(),
                restaurant.getLatitude(),
                restaurant.getLongitude(),
                restaurant.isActive(),
                UserResponse.from(restaurant.getUser()),
                restaurant.getCreatedAt()
        );
    }
}
