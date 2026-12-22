package com.tomato.customer.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.customer.dto.CustomerProfileResponse;
import com.tomato.customer.service.CustomerService;
import com.tomato.security.authentication.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/customers")
@Tag(name = "Customers", description = "Customer-protected profile endpoints (Role: CUSTOMER)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class CustomerController {

    private final CustomerService customerService;

    public CustomerController(CustomerService customerService) {
        this.customerService = customerService;
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(summary = "Get authenticated customer profile", description = "Requires role CUSTOMER.")
    public ResponseEntity<ApiResponse<CustomerProfileResponse>> getMyCustomerProfile(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(customerService.getProfileByUserId(principal.getId())));
    }
}
