package com.tomato.rider.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.rider.dto.RiderProfileResponse;
import com.tomato.rider.dto.UpdateRiderAvailabilityRequest;
import com.tomato.rider.dto.UpdateRiderCapacityRequest;
import com.tomato.rider.service.RiderService;
import com.tomato.security.authentication.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider profile and real-time location management endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class RiderController {

    private final RiderService riderService;

    public RiderController(RiderService riderService) {
        this.riderService = riderService;
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(summary = "Get authenticated rider profile", description = "Requires role RIDER.")
    public ResponseEntity<ApiResponse<RiderProfileResponse>> getMyRiderProfile(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderService.getProfileByUserId(principal.getId())));
    }

    @PutMapping("/me")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Update authenticated rider order capacity",
            description = "Requires role RIDER. Capacity must be positive and >= assigned order count."
    )
    public ResponseEntity<ApiResponse<RiderProfileResponse>> updateMyRiderCapacity(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateRiderCapacityRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderService.updateCapacity(principal.getId(), request)));
    }

    @PatchMapping("/me/availability")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Update operational availability status",
            description = "Requires role RIDER. Becoming AVAILABLE still requires a fresh location heartbeat."
    )
    public ResponseEntity<ApiResponse<RiderProfileResponse>> updateMyAvailability(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateRiderAvailabilityRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                riderService.updateOperationalAvailability(principal.getId(), request)
        ));
    }
}
