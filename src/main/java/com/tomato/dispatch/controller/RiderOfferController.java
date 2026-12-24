package com.tomato.dispatch.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.dispatch.dto.RiderOfferActionResponse;
import com.tomato.dispatch.dto.RiderOffersResponse;
import com.tomato.dispatch.service.RiderOfferService;
import com.tomato.security.authentication.UserPrincipal;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider profile, live location, and dispatch offer lifecycle endpoints")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class RiderOfferController {

    private final RiderOfferService riderOfferService;

    public RiderOfferController(RiderOfferService riderOfferService) {
        this.riderOfferService = riderOfferService;
    }

    @GetMapping("/{id}/offers")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Get actionable dispatch offers for the authenticated rider",
            description = "RIDER (own ID only). Returns non-expired PENDING offers without unnecessary customer personal data."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Actionable pending offers retrieved"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role forbidden, spoofing another rider ID, or inactive rider",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<RiderOffersResponse>> getPendingOffers(
            @PathVariable("id") UUID riderId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderOfferService.getPendingOffers(riderId, principal)));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Accept a pending dispatch offer",
            description = "RIDER (own offer only). Validates live online status, non-expired timeout, PAID payment, "
                    + "unassigned READY order, and remaining rider capacity under PostgreSQL row locks."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Offer accepted and order assigned atomically"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role forbidden, spoofing another rider ID/offer, or inactive rider",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Offer or rider not found",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Offer expired, already handled, offline rider, order assigned/ineligible, or rider capacity full",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<RiderOfferActionResponse>> acceptOffer(
            @PathVariable("id") UUID riderId,
            @PathVariable("offerId") UUID offerId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderOfferService.acceptOffer(riderId, offerId, principal)));
    }

    @PostMapping("/{id}/offers/{offerId}/reject")
    @PreAuthorize("hasRole('RIDER')")
    @Operation(
            summary = "Reject a pending dispatch offer (additional convenience API)",
            description = "RIDER (own offer only). Atomically marks offer REJECTED, excludes this rider for the order, "
                    + "and enqueues asynchronous discovery for the next nearest eligible rider."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Offer rejected and next-rider dispatch scheduled"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role forbidden or spoofing another rider",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Offer not found",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Offer already expired or responded",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<RiderOfferActionResponse>> rejectOffer(
            @PathVariable("id") UUID riderId,
            @PathVariable("offerId") UUID offerId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(riderOfferService.rejectOffer(riderId, offerId, principal)));
    }
}
