package com.tomato.restaurant.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.restaurant.dto.RestaurantProfileResponse;
import com.tomato.restaurant.dto.UpdateRestaurantProfileRequest;
import com.tomato.restaurant.service.RestaurantService;
import com.tomato.security.authentication.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Restaurants", description = "Restaurant-protected profile endpoints (Role: RESTAURANT)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class RestaurantController {

    private final RestaurantService restaurantService;

    public RestaurantController(RestaurantService restaurantService) {
        this.restaurantService = restaurantService;
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('RESTAURANT')")
    @Operation(summary = "Get authenticated restaurant profile", description = "Requires role RESTAURANT.")
    public ResponseEntity<ApiResponse<RestaurantProfileResponse>> getMyRestaurantProfile(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(restaurantService.getProfileByUserId(principal.getId())));
    }

    @PutMapping("/me")
    @PreAuthorize("hasRole('RESTAURANT')")
    @Operation(
            summary = "Update authenticated restaurant details and location",
            description = "Requires role RESTAURANT. Validates latitude [-90, 90] and longitude [-180, 180]."
    )
    public ResponseEntity<ApiResponse<RestaurantProfileResponse>> updateMyRestaurantProfile(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateRestaurantProfileRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(restaurantService.updateProfile(principal.getId(), request)));
    }
}
