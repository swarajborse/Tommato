package com.tomato.admin.controller;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.NearbyRiderCandidate;
import com.tomato.rider.dto.RiderEligibilityResult;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.service.RiderDispatchEligibilityService;
import com.tomato.rider.service.RiderLocationQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/api/admin/riders")
@Tag(name = "Admin Riders", description = "Admin inspection endpoints for live Redis GEO rider availability (Role: ADMIN)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class AdminRiderController {

    private final RiderLocationQueryService locationQueryService;
    private final RiderDispatchEligibilityService eligibilityService;
    private final RiderLocationProperties locationProperties;

    public AdminRiderController(
            RiderLocationQueryService locationQueryService,
            RiderDispatchEligibilityService eligibilityService,
            RiderLocationProperties locationProperties
    ) {
        this.locationQueryService = locationQueryService;
        this.eligibilityService = eligibilityService;
        this.locationProperties = locationProperties;
    }

    @GetMapping("/nearby")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Search nearby available riders via Redis GEO", description = "Requires role ADMIN.")
    public ResponseEntity<ApiResponse<List<NearbyRiderCandidate>>> findNearbyRiders(
            @RequestParam @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @RequestParam @DecimalMin("-180.0") @DecimalMax("180.0") double lng,
            @RequestParam(required = false) @Positive Double radiusKm,
            @RequestParam(defaultValue = "20") @Positive int limit
    ) {
        double effectiveRadius = radiusKm != null ? radiusKm : locationProperties.searchRadiusKm();
        return ResponseEntity.ok(ApiResponse.success(
                locationQueryService.findNearbyAvailableRiders(lat, lng, effectiveRadius, limit)
        ));
    }

    @GetMapping("/{riderId}/location")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Inspect latest live Redis location for a rider", description = "Requires role ADMIN.")
    public ResponseEntity<ApiResponse<RiderLocationSnapshot>> getRiderLocation(@PathVariable UUID riderId) {
        RiderLocationSnapshot snapshot = locationQueryService.getLatestLocation(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("No live location recorded for rider"));
        return ResponseEntity.ok(ApiResponse.success(snapshot));
    }

    @GetMapping("/{riderId}/eligibility")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Inspect dispatch eligibility of a rider", description = "Requires role ADMIN.")
    public ResponseEntity<ApiResponse<RiderEligibilityResult>> checkRiderEligibility(@PathVariable UUID riderId) {
        return ResponseEntity.ok(ApiResponse.success(eligibilityService.checkDispatchEligibility(riderId)));
    }
}
