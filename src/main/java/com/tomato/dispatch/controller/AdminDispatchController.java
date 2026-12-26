package com.tomato.dispatch.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.dispatch.dto.AdminDispatchOrderResponse;
import com.tomato.dispatch.service.DispatchQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/dispatch")
@Tag(name = "Admin Dispatch", description = "Administrative dispatch workflow and audit inspection endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class AdminDispatchController {

    private final DispatchQueryService dispatchQueryService;

    public AdminDispatchController(DispatchQueryService dispatchQueryService) {
        this.dispatchQueryService = dispatchQueryService;
    }

    @GetMapping("/orders/{orderId}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Inspect dispatch workflow, offers, and history for an order")
    public ResponseEntity<ApiResponse<AdminDispatchOrderResponse>> getOrderDispatchState(
            @PathVariable UUID orderId
    ) {
        return ResponseEntity.ok(ApiResponse.success(dispatchQueryService.getAdminOrderDispatchState(orderId)));
    }
}
