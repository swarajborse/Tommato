package com.tomato.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.admin.bootstrap.AdminBootstrapProperties;
import com.tomato.dispatch.config.DispatchProperties;
import com.tomato.eval.config.EvalProperties;
import com.tomato.payment.security.PaymentWebhookProperties;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.security.jwt.JwtProperties;
import com.tomato.security.ratelimit.RateLimitProperties;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.tracking.config.TrackingProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class StartupSecretsValidatorTest {

    private static final String VALID_SECRET = "prod-grade-cryptographic-secret-key-at-least-32-bytes";
    private static final PaymentWebhookProperties VALID_WEBHOOK =
            new PaymentWebhookProperties("prod-webhook-signing-secret-key-2026", 300L);
    private static final RiderLocationProperties VALID_RIDER_LOC = new RiderLocationProperties(
            60L, 60L, 5.0, 10000L, "tomato:riders:geo", "tomato:riders:last_seen", "tomato:riders:availability"
    );
    private static final DispatchProperties VALID_DISPATCH = new DispatchProperties(
            5.0, 30L, 10, 1000L, 2000L, 30L
    );
    private static final TrackingProperties VALID_TRACKING = TrackingProperties.defaults();
    private static final SupportAiProperties VALID_AI = SupportAiProperties.defaults();
    private static final EvalProperties VALID_EVAL = EvalProperties.defaults();
    private static final RateLimitProperties VALID_RATE_LIMIT = RateLimitProperties.defaults();

    @Test
    void shouldFailWhenJwtSecretIsMissingOrTooShort() {
        MockEnvironment env = new MockEnvironment();
        StartupSecretsValidator blankValidator = new StartupSecretsValidator(
                env,
                new JwtProperties("", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        StartupSecretsValidator shortValidator = new StartupSecretsValidator(
                env,
                new JwtProperties("too-short", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );

        assertThatThrownBy(blankValidator::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(shortValidator::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldFailWhenPaymentWebhookOrRiderLocationConfigIsInvalid() {
        MockEnvironment env = new MockEnvironment();
        StartupSecretsValidator blankWebhook = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                new PaymentWebhookProperties("", 300L),
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        StartupSecretsValidator invalidTolerance = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                new PaymentWebhookProperties("prod-webhook-signing-secret-key-2026", 0L),
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        StartupSecretsValidator invalidRadius = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                new RiderLocationProperties(60L, 60L, 0.0, 10000L, "geo", "seen", "avail"),
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        StartupSecretsValidator invalidDispatchTimeout = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                new DispatchProperties(5.0, 0L, 10, 1000L, 2000L, 30L),
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        StartupSecretsValidator invalidTrackingSpeed = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                new TrackingProperties(
                        new TrackingProperties.SseProperties(1800000L, 15000L, 20, 5000),
                        new TrackingProperties.EtaProperties(0.0, 3, 5.0),
                        true
                ),
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );

        assertThatThrownBy(blankWebhook::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(invalidTolerance::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(invalidRadius::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(invalidDispatchTimeout::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(invalidTrackingSpeed::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldFailInProdWhenRequiredSecretsOrRedisHostAreMissingOrPlaceholder() {
        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.datasource.password", "dbpass")
                .withProperty("spring.data.redis.host", "redis");
        prodEnv.setActiveProfiles("prod");

        StartupSecretsValidator placeholderJwt = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties("replace-with-a-cryptographically-secure-secret-at-least-32-chars", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        assertThatThrownBy(placeholderJwt::validateConfiguration).isInstanceOf(IllegalStateException.class);

        StartupSecretsValidator placeholderWebhook = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                new PaymentWebhookProperties("replace-with-webhook-secret", 300L),
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        assertThatThrownBy(placeholderWebhook::validateConfiguration).isInstanceOf(IllegalStateException.class);

        StartupSecretsValidator missingAdmin = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", "Admin"),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        assertThatThrownBy(missingAdmin::validateConfiguration).isInstanceOf(IllegalStateException.class);

        MockEnvironment missingRedisEnv = new MockEnvironment()
                .withProperty("spring.datasource.password", "secure-db-pass");
        missingRedisEnv.setActiveProfiles("prod");
        StartupSecretsValidator missingRedis = new StartupSecretsValidator(
                missingRedisEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );
        assertThatThrownBy(missingRedis::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldPassInProdWhenAllRequiredSecretsAreConfigured() {
        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.datasource.password", "secure-db-pass")
                .withProperty("spring.data.redis.host", "redis");
        prodEnv.setActiveProfiles("prod");

        StartupSecretsValidator validator = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );

        assertThatCode(validator::validateConfiguration).doesNotThrowAnyException();
    }

    @Test
    void shouldFailWhenRateLimitConfigurationIsInvalid() {
        MockEnvironment env = new MockEnvironment();
        RateLimitProperties invalidRateLimit = new RateLimitProperties(
                true,
                "tomato:rl",
                false,
                1,
                new RateLimitProperties.PolicyProperties(0, 60L),
                new RateLimitProperties.PolicyProperties(10, 60L),
                new RateLimitProperties.PolicyProperties(60, 60L),
                new RateLimitProperties.PolicyProperties(30, 60L),
                new RateLimitProperties.PolicyProperties(600, 60L),
                new RateLimitProperties.PolicyProperties(0, 60L),
                new RateLimitProperties.PolicyProperties(20, 60L)
        );
        StartupSecretsValidator validator = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                VALID_DISPATCH,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                invalidRateLimit
        );

        assertThatThrownBy(validator::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("auth-login");
    }

    @Test
    void shouldFailWhenDispatchBatchingMaxOrdersExceedsTwo() {
        MockEnvironment env = new MockEnvironment();
        DispatchProperties invalidBatching = new DispatchProperties(
                5.0, 30L, 10, 1000L, 2000L, 30L,
                new DispatchProperties.BatchingProperties(true, 3, 1.5, 3.0)
        );
        StartupSecretsValidator validator = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                invalidBatching,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );

        assertThatThrownBy(validator::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("batching");
    }

    @Test
    void shouldFailWhenDispatchSurgeRadiusMultiplierIsLessThanOne() {
        MockEnvironment env = new MockEnvironment();
        DispatchProperties invalidSurge = new DispatchProperties(
                5.0, 30L, 10, 1000L, 2000L, 30L,
                DispatchProperties.BatchingProperties.defaults(),
                new DispatchProperties.SurgeProperties(true, 1.5, 0.8, 0.75)
        );
        StartupSecretsValidator validator = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK,
                VALID_RIDER_LOC,
                invalidSurge,
                VALID_TRACKING,
                VALID_AI,
                VALID_EVAL,
                VALID_RATE_LIMIT
        );

        assertThatThrownBy(validator::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("surge");
    }
}
