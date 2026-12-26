package com.tomato.eval.controller;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.common.response.ApiResponse;
import com.tomato.eval.config.EvalProperties;
import com.tomato.eval.dto.EvalActorsRequest;
import com.tomato.eval.dto.EvalActorsResponse;
import com.tomato.eval.service.EvalActorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@Tag(
        name = "Evaluation",
        description = "Feature-flagged evaluation harness endpoints (disabled by default via EVAL_ENABLED=false)"
)
public class EvalController {

    private final EvalProperties properties;
    private final EvalActorService evalActorService;
    private final Validator validator;

    public EvalController(EvalProperties properties, EvalActorService evalActorService, Validator validator) {
        this.properties = properties;
        this.evalActorService = evalActorService;
        this.validator = validator;
    }

    @PostMapping("/actors")
    @Operation(
            summary = "Create or reuse persisted evaluation actors with real JWTs and Redis GEO locations",
            description = "Disabled by default (returns HTTP 404 when EVAL_ENABLED=false). "
                    + "When explicitly enabled, repeatably persists/reuses isolated @eval.tomatolive.internal actors, "
                    + "seeds rider coordinates and heartbeats in Redis GEO, and returns real HS256 JWTs without exposing passwords."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Evaluation actors created or reused"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Validation error, max actor limit exceeded, or capacity below assigned orders",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Evaluation endpoint is disabled (EVAL_ENABLED=false)",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "Redis location store unavailable",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<EvalActorsResponse>> createActors(
            @RequestBody(required = false) EvalActorsRequest request
    ) {
        // Check flag BEFORE bean validation so any request returns HTTP 404 while disabled.
        if (!properties.enabled()) {
            throw new ResourceNotFoundException("Evaluation actor endpoint is disabled");
        }
        if (request == null) {
            throw new BadRequestException("Request body is required");
        }
        Set<ConstraintViolation<EvalActorsRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        return ResponseEntity.ok(ApiResponse.success(evalActorService.createOrReuseActors(request)));
    }
}
