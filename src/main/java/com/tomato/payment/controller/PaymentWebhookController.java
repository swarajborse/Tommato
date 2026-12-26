package com.tomato.payment.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.payment.dto.WebhookAckResponse;
import com.tomato.payment.webhook.PaymentWebhookService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(
        name = "Payment Webhooks",
        description = "HMAC-SHA256 verified payment provider webhook processing with replay and idempotency protection"
)
public class PaymentWebhookController {

    private final PaymentWebhookService webhookService;

    public PaymentWebhookController(PaymentWebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping("/webhook")
    @Operation(
            summary = "Process signed payment provider webhook",
            description = "Verifies X-Signature (t=<unix_seconds>,v1=<hex HMAC-SHA256 of '<t>.<rawBody>'>) "
                    + "against raw request bytes before JSON parsing, enforces timestamp tolerance, and guarantees durable event idempotency. "
                    + "Call POST /api/payments/initiate first so a PENDING payment record exists (missing payment records are rejected with HTTP 404)."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Webhook processed or duplicate acknowledged"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Malformed payload, validation error, amount mismatch, or currency mismatch",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Missing, malformed, invalid, or expired webhook signature",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Referenced order or payment record not found",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Event ID payload conflict, already-paid order, or non-pending payment state",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<WebhookAckResponse>> handleWebhook(
            @Parameter(description = "HMAC-SHA256 signature header: t=<unix_seconds>,v1=<hex_digest>", required = true)
            @RequestHeader(value = "X-Signature", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        WebhookAckResponse ack = webhookService.processWebhook(signatureHeader, rawBody);
        return ResponseEntity.ok(ApiResponse.success(ack));
    }
}
