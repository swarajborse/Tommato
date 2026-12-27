package com.tomato.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.cors")
public record CorsProperties(List<String> allowedOrigins) {

    public CorsProperties {
        List<String> cleaned = allowedOrigins == null
                ? List.of()
                : allowedOrigins.stream()
                        .map(origin -> origin == null ? "" : origin.trim())
                        .filter(origin -> !origin.isEmpty())
                        .map(origin -> origin.replaceAll("/+$", ""))
                        .distinct()
                        .toList();

        for (String origin : cleaned) {
            if ("*".equals(origin)) {
                throw new IllegalStateException("CORS_ALLOWED_ORIGINS must not contain wildcard '*'");
            }
        }
        allowedOrigins = cleaned;
    }
}
