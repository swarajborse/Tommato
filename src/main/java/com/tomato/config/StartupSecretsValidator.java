package com.tomato.config;

import com.tomato.admin.bootstrap.AdminBootstrapProperties;
import com.tomato.security.jwt.JwtProperties;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class StartupSecretsValidator {

    private static final int MIN_JWT_SECRET_BYTES = 32;

    private final Environment environment;
    private final JwtProperties jwtProperties;
    private final AdminBootstrapProperties adminProperties;

    public StartupSecretsValidator(
            Environment environment,
            JwtProperties jwtProperties,
            AdminBootstrapProperties adminProperties
    ) {
        this.environment = environment;
        this.jwtProperties = jwtProperties;
        this.adminProperties = adminProperties;
    }

    @PostConstruct
    void validateConfiguration() {
        String jwtSecret = jwtProperties.secret();
        if (!StringUtils.hasText(jwtSecret)
                || jwtSecret.getBytes(StandardCharsets.UTF_8).length < MIN_JWT_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be set and at least 32 bytes long");
        }
        if (jwtProperties.expirationMs() <= 0) {
            throw new IllegalStateException("JWT_EXPIRATION must be a positive duration in milliseconds");
        }

        if (environment.acceptsProfiles(Profiles.of("prod"))) {
            String lowerSecret = jwtSecret.toLowerCase(Locale.ROOT);
            if (lowerSecret.contains("replace-with")
                    || lowerSecret.contains("change-this")
                    || lowerSecret.contains("changeme")) {
                throw new IllegalStateException("JWT_SECRET must not use placeholder values in production");
            }
            if (!StringUtils.hasText(environment.getProperty("spring.datasource.password"))) {
                throw new IllegalStateException("DATABASE_PASSWORD must be configured in production");
            }
            if (!StringUtils.hasText(adminProperties.email()) || !StringUtils.hasText(adminProperties.password())) {
                throw new IllegalStateException("ADMIN_EMAIL and ADMIN_PASSWORD must be configured in production");
            }
        }
    }
}
