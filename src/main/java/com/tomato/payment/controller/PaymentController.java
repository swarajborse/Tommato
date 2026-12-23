package com.tomato.payment.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.payment.dto.InitiatePaymentRequest;
import com.tomato.payment.dto.PaymentResponse;
import com.tomato.payment.service.PaymentService;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(
        name = "Payments",
        description = "Mock payment initiation (non-mandatory helper endpoint) and order payment lookup"
)
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/initiate")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Initiate a pending mock payment for an order",
            description = "CUSTOMER only. Uses the server-side order total and currency to create a PENDING payment. "
                    + "Payment completion occurs exclusively through signed POST /api/payments/webhook events."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Pending payment created"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Existing pending payment returned"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Order not found or not owned by caller",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Order not in PLACED state or already paid",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<PaymentResponse>> initiatePayment(
            @Valid @RequestBody InitiatePaymentRequest request,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        PaymentService.PaymentInitiationOutcome outcome = paymentService.initiatePayment(request, principal);
        return ResponseEntity.status(outcome.httpStatus()).body(ApiResponse.success(outcome.payment()));
    }

    @GetMapping("/orders/{orderId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'RESTAURANT', 'ADMIN')")
    @Operation(
            summary = "Get latest payment record for an order",
            description = "Accessible to owning CUSTOMER, owning RESTAURANT, or ADMIN."
    )
    public ResponseEntity<ApiResponse<PaymentResponse>> getPaymentForOrder(
            @PathVariable UUID orderId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(paymentService.getLatestPaymentForOrder(orderId, principal)));
    }
}
