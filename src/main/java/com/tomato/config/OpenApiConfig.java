package com.tomato.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI tomatoLiveOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Tomato Live API")
                        .version("v8 (Phase 8)")
                        .description("Tomato Live backend API: JWT RBAC security, idempotent order creation & state machine, HMAC-SHA256 payment webhooks, Redis GEO rider location & offline detection, asynchronous outbox dispatch & rider offers, real-time SSE tracking & ETA calculation, grounded AI support & delay classification, and feature-flagged evaluation actor bootstrap.")
                        .contact(new Contact().name("Tomato Live Engineering")))
                .components(new Components()
                        .addSecuritySchemes(
                                BEARER_AUTH_SCHEME,
                                new SecurityScheme()
                                        .name(BEARER_AUTH_SCHEME)
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("Provide the JWT access token obtained from POST /api/auth/login")
                        ));
    }
}
