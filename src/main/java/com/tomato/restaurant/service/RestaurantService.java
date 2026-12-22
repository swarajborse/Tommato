package com.tomato.restaurant.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.restaurant.dto.RestaurantProfileResponse;
import com.tomato.restaurant.dto.UpdateRestaurantProfileRequest;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RestaurantService {

    private final RestaurantRepository restaurantRepository;

    public RestaurantService(RestaurantRepository restaurantRepository) {
        this.restaurantRepository = restaurantRepository;
    }

    @Transactional(readOnly = true)
    public RestaurantProfileResponse getProfileByUserId(UUID userId) {
        Restaurant restaurant = findByUserIdOrThrow(userId);
        return RestaurantProfileResponse.from(restaurant);
    }

    @Transactional
    public RestaurantProfileResponse updateProfile(UUID userId, UpdateRestaurantProfileRequest request) {
        if (!Double.isFinite(request.latitude()) || !Double.isFinite(request.longitude())) {
            throw new com.tomato.common.exception.BadRequestException("Latitude and longitude must be finite numbers");
        }
        Restaurant restaurant = findByUserIdOrThrow(userId);
        restaurant.setName(request.name().trim());
        restaurant.setAddress(request.address().trim());
        restaurant.setLatitude(request.latitude());
        restaurant.setLongitude(request.longitude());
        return RestaurantProfileResponse.from(restaurantRepository.save(restaurant));
    }

    private Restaurant findByUserIdOrThrow(UUID userId) {
        return restaurantRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Restaurant profile not found"));
    }
}
