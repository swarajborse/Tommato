package com.tomato.config;

import com.tomato.admin.bootstrap.AdminBootstrapProperties;
import com.tomato.payment.security.PaymentWebhookProperties;
import com.tomato.rider.config.RiderLocationProperties;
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
    private final PaymentWebhookProperties paymentWebhookProperties;
    private final RiderLocationProperties riderLocationProperties;

    public StartupSecretsValidator(
            Environment environment,
            JwtProperties jwtProperties,
            AdminBootstrapProperties adminProperties,
            PaymentWebhookProperties paymentWebhookProperties,
            RiderLocationProperties riderLocationProperties
    ) {
        this.environment = environment;
        this.jwtProperties = jwtProperties;
        this.adminProperties = adminProperties;
        this.paymentWebhookProperties = paymentWebhookProperties;
        this.riderLocationProperties = riderLocationProperties;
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
        if (!StringUtils.hasText(paymentWebhookProperties.secret())) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET must be configured");
        }
        if (paymentWebhookProperties.toleranceSeconds() <= 0) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_TOLERANCE_SECONDS must be positive");
        }
        validateRiderLocationConfiguration();

        if (environment.acceptsProfiles(Profiles.of("prod"))) {
            if (isPlaceholder(jwtSecret)) {
                throw new IllegalStateException("JWT_SECRET must not use placeholder values in production");
            }
            if (isPlaceholder(paymentWebhookProperties.secret())) {
                throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET must not use placeholder values in production");
            }
            if (!StringUtils.hasText(environment.getProperty("spring.datasource.password"))) {
                throw new IllegalStateException("DATABASE_PASSWORD must be configured in production");
            }
            if (!StringUtils.hasText(environment.getProperty("spring.data.redis.host"))) {
                throw new IllegalStateException("REDIS_HOST must be configured in production");
            }
            String redisPassword = environment.getProperty("spring.data.redis.password");
            if (StringUtils.hasText(redisPassword) && isPlaceholder(redisPassword)) {
                throw new IllegalStateException("REDIS_PASSWORD must not use placeholder values in production");
            }
            if (!StringUtils.hasText(adminProperties.email()) || !StringUtils.hasText(adminProperties.password())) {
                throw new IllegalStateException("ADMIN_EMAIL and ADMIN_PASSWORD must be configured in production");
            }
        }
    }

    private void validateRiderLocationConfiguration() {
        if (riderLocationProperties.offlineThresholdSeconds() <= 0
                || riderLocationProperties.maxAgeSeconds() <= 0
                || riderLocationProperties.offlineCheckIntervalMs() <= 0
                || !Double.isFinite(riderLocationProperties.searchRadiusKm())
                || riderLocationProperties.searchRadiusKm() <= 0.0) {
            throw new IllegalStateException("Rider location thresholds, interval, and search radius must be positive");
        }
        if (!StringUtils.hasText(riderLocationProperties.geoKey())
                || !StringUtils.hasText(riderLocationProperties.lastSeenKey())
                || !StringUtils.hasText(riderLocationProperties.availabilityKey())) {
            throw new IllegalStateException("Rider location Redis keys must be non-blank");
        }
    }

    private boolean isPlaceholder(String secret) {
        String lower = secret.toLowerCase(Locale.ROOT);
        return lower.contains("replace-with")
                || lower.contains("change-this")
                || lower.contains("changeme");
    }
}
