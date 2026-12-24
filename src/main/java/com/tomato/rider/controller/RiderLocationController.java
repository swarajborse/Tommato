package com.tomato.rider.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.rider.dto.RiderLocationUpdateRequest;
import com.tomato.rider.dto.RiderLocationUpdateResponse;
import com.tomato.rider.service.RiderLocationService;
import com.tomato.security.authentication.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider profile and real-time location management endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class RiderLocationController {

    private final RiderLocationService riderLocationService;

    public RiderLocationController(RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    @PreAuthorize("hasAnyRole('RIDER', 'ADMIN')")
    @Operation(
            summary = "Ingest rider GPS location heartbeat",
            description = "RIDER (own ID only) or ADMIN. Server receive time is authoritative for online/offline tracking."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Location and heartbeat updated"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Invalid coordinates or accuracy",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role forbidden, rider ID spoofing attempt, or inactive rider",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "Location store (Redis) unavailable",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<RiderLocationUpdateResponse>> updateLocation(
            @PathVariable("id") UUID riderId,
            @Valid @RequestBody RiderLocationUpdateRequest request,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        RiderLocationUpdateResponse response = riderLocationService.updateRiderLocation(riderId, request, principal);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
