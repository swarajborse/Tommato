package com.tomato.config;

import com.tomato.admin.bootstrap.AdminBootstrapProperties;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.eval.config.EvalProperties;
import com.tomato.payment.security.PaymentWebhookProperties;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.security.jwt.JwtProperties;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.tracking.config.TrackingProperties;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class StartupSecretsValidator {

    private static final Logger log = LoggerFactory.getLogger(StartupSecretsValidator.class);
    private static final int MIN_JWT_SECRET_BYTES = 32;

    private final Environment environment;
    private final JwtProperties jwtProperties;
    private final AdminBootstrapProperties adminProperties;
    private final PaymentWebhookProperties paymentWebhookProperties;
    private final RiderLocationProperties riderLocationProperties;
    private final DispatchProperties dispatchProperties;
    private final TrackingProperties trackingProperties;
    private final SupportAiProperties supportAiProperties;
    private final EvalProperties evalProperties;

    public StartupSecretsValidator(
            Environment environment,
            JwtProperties jwtProperties,
            AdminBootstrapProperties adminProperties,
            PaymentWebhookProperties paymentWebhookProperties,
            RiderLocationProperties riderLocationProperties,
            DispatchProperties dispatchProperties,
            TrackingProperties trackingProperties,
            SupportAiProperties supportAiProperties,
            EvalProperties evalProperties
    ) {
        this.environment = environment;
        this.jwtProperties = jwtProperties;
        this.adminProperties = adminProperties;
        this.paymentWebhookProperties = paymentWebhookProperties;
        this.riderLocationProperties = riderLocationProperties;
        this.dispatchProperties = dispatchProperties;
        this.trackingProperties = trackingProperties;
        this.supportAiProperties = supportAiProperties;
        this.evalProperties = evalProperties;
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
        validateDispatchConfiguration();
        validateTrackingConfiguration();
        validateSupportAiConfiguration();
        validateEvalConfiguration();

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

    private void validateDispatchConfiguration() {
        if (!Double.isFinite(dispatchProperties.searchRadiusKm())
                || dispatchProperties.searchRadiusKm() <= 0.0
                || dispatchProperties.offerTimeoutSeconds() <= 0
                || dispatchProperties.maxAttempts() <= 0
                || dispatchProperties.outboxPollIntervalMs() <= 0
                || dispatchProperties.expirationCheckIntervalMs() <= 0
                || dispatchProperties.exhaustedRetryDelaySeconds() < 0) {
            throw new IllegalStateException("Dispatch radius, timeout, attempt limit, and intervals must be valid");
        }
    }

    private void validateTrackingConfiguration() {
        TrackingProperties.SseProperties sse = trackingProperties.sse();
        TrackingProperties.EtaProperties eta = trackingProperties.eta();
        if (sse.timeoutMs() <= 0
                || sse.heartbeatIntervalMs() <= 0
                || sse.maxConnectionsPerOrder() <= 0
                || sse.maxTotalConnections() <= 0) {
            throw new IllegalStateException("Tracking SSE timeout, heartbeat interval, and connection caps must be positive");
        }
        if (!Double.isFinite(eta.averageSpeedKmh())
                || eta.averageSpeedKmh() <= 0.0
                || !Double.isFinite(eta.minimumSpeedKmh())
                || eta.minimumSpeedKmh() <= 0.0
                || eta.averageSpeedKmh() < eta.minimumSpeedKmh()
                || eta.pickupBufferMinutes() < 0) {
            throw new IllegalStateException("Tracking ETA speed bounds and pickup buffer must be valid");
        }
    }

    private void validateSupportAiConfiguration() {
        SupportAiProperties.DelayThresholds thresholds = supportAiProperties.delayThresholds();
        if (supportAiProperties.timeoutMs() <= 0
                || supportAiProperties.maxOutputTokens() <= 0
                || supportAiProperties.maxQuestionLength() <= 0
                || supportAiProperties.rateLimitPerMinute() <= 0) {
            throw new IllegalStateException("AI support timeout, token cap, question length, and rate limit must be positive");
        }
        if (thresholds.restaurantPreparationMinutes() <= 0
                || thresholds.dispatchWaitMinutes() <= 0
                || thresholds.deliveryTravelBufferMinutes() < 0
                || thresholds.riderStaleSeconds() <= 0) {
            throw new IllegalStateException("Delay analysis thresholds must be positive");
        }
    }

    private void validateEvalConfiguration() {
        if (evalProperties.maxRiders() <= 0
                || evalProperties.maxRestaurants() <= 0
                || evalProperties.maxCustomers() <= 0) {
            throw new IllegalStateException("Evaluation actor max limits must be positive");
        }
        if (evalProperties.enabled()) {
            log.warn("Evaluation endpoint POST /api/eval/actors is ENABLED (EVAL_ENABLED=true). "
                    + "Disable it outside controlled challenge evaluation runs.");
        }
    }

    private boolean isPlaceholder(String secret) {
        String lower = secret.toLowerCase(Locale.ROOT);
        return lower.contains("replace-with")
                || lower.contains("change-this")
                || lower.contains("changeme");
    }
}
