package com.tomato.restaurant.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.restaurant.dto.RestaurantProfileResponse;
import com.tomato.restaurant.dto.UpdateRestaurantProfileRequest;
import com.tomato.restaurant.service.RestaurantService;
import com.tomato.security.authentication.UserPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/restaurants")
public class RestaurantController {

    private final RestaurantService restaurantService;

    public RestaurantController(RestaurantService restaurantService) {
        this.restaurantService = restaurantService;
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('RESTAURANT')")
    public ResponseEntity<ApiResponse<RestaurantProfileResponse>> getMyRestaurantProfile(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(restaurantService.getProfileByUserId(principal.getId())));
    }

    @PutMapping("/me")
    @PreAuthorize("hasRole('RESTAURANT')")
    public ResponseEntity<ApiResponse<RestaurantProfileResponse>> updateMyRestaurantProfile(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateRestaurantProfileRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(restaurantService.updateProfile(principal.getId(), request)));
    }
}
