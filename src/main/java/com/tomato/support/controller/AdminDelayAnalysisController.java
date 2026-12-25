package com.tomato.support.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.delay.DelayAnalysisService;
import com.tomato.support.dto.DelayAnalysisResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/orders")
@Tag(name = "Admin Operations", description = "Administrative read-only diagnostics and delay classification endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class AdminDelayAnalysisController {

    private final DelayAnalysisService delayAnalysisService;

    public AdminDelayAnalysisController(DelayAnalysisService delayAnalysisService) {
        this.delayAnalysisService = delayAnalysisService;
    }

    @GetMapping("/{id}/delay-analysis")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(
            summary = "Classify potential delivery delay reasons using deterministic backend evidence",
            description = "ADMIN only (additional operations API). Read-only analysis over order timeline, "
                    + "dispatch history, and rider location freshness."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Delay analysis returned"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Non-admin caller rejected",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<DelayAnalysisResponse>> getDelayAnalysis(
            @PathVariable("id") UUID orderId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(delayAnalysisService.analyzeOrderForAdmin(orderId, principal)));
    }
}
