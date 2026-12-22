package com.tomato.rider.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.rider.dto.RiderProfileResponse;
import com.tomato.rider.dto.UpdateRiderCapacityRequest;
import com.tomato.rider.service.RiderService;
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
@RequestMapping("/api/riders")
public class RiderController {

    private final RiderService riderService;

    public RiderController(RiderService riderService) {
        this.riderService = riderService;
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<ApiResponse<RiderProfileResponse>> getMyRiderProfile(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderService.getProfileByUserId(principal.getId())));
    }

    @PutMapping("/me")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<ApiResponse<RiderProfileResponse>> updateMyRiderCapacity(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateRiderCapacityRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderService.updateCapacity(principal.getId(), request)));
    }
}
