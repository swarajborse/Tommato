package com.tomato.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.admin.bootstrap.AdminBootstrapProperties;
import com.tomato.payment.security.PaymentWebhookProperties;
import com.tomato.security.jwt.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class StartupSecretsValidatorTest {

    private static final String VALID_SECRET = "prod-grade-cryptographic-secret-key-at-least-32-bytes";
    private static final PaymentWebhookProperties VALID_WEBHOOK =
            new PaymentWebhookProperties("prod-webhook-signing-secret-key-2026", 300L);

    @Test
    void shouldFailWhenJwtSecretIsMissingOrTooShort() {
        MockEnvironment env = new MockEnvironment();
        StartupSecretsValidator blankValidator = new StartupSecretsValidator(
                env,
                new JwtProperties("", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK
        );
        StartupSecretsValidator shortValidator = new StartupSecretsValidator(
                env,
                new JwtProperties("too-short", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK
        );

        assertThatThrownBy(blankValidator::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(shortValidator::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldFailWhenPaymentWebhookConfigIsMissingOrInvalid() {
        MockEnvironment env = new MockEnvironment();
        StartupSecretsValidator blankWebhook = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                new PaymentWebhookProperties("", 300L)
        );
        StartupSecretsValidator invalidTolerance = new StartupSecretsValidator(
                env,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", ""),
                VALID_WEBHOOK_ZERO_TOLERANCE()
        );

        assertThatThrownBy(blankWebhook::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(invalidTolerance::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    private static PaymentWebhookProperties VALID_WEBHOOK_ZERO_TOLERANCE() {
        return new PaymentWebhookProperties("prod-webhook-signing-secret-key-2026", 0L);
    }

    @Test
    void shouldFailInProdWhenRequiredSecretsAreMissingOrPlaceholder() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.datasource.password", "dbpass");
        prodEnv.setActiveProfiles("prod");

        StartupSecretsValidator placeholderJwt = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties("replace-with-a-cryptographically-secure-secret-at-least-32-chars", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                VALID_WEBHOOK
        );
        assertThatThrownBy(placeholderJwt::validateConfiguration).isInstanceOf(IllegalStateException.class);

        StartupSecretsValidator placeholderWebhook = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                new PaymentWebhookProperties("replace-with-webhook-secret", 300L)
        );
        assertThatThrownBy(placeholderWebhook::validateConfiguration).isInstanceOf(IllegalStateException.class);

        StartupSecretsValidator missingAdmin = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", "Admin"),
                VALID_WEBHOOK
        );
        assertThatThrownBy(missingAdmin::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldPassInProdWhenAllRequiredSecretsAreConfigured() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.datasource.password", "secure-db-pass");
        prodEnv.setActiveProfiles("prod");

        StartupSecretsValidator validator = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin"),
                VALID_WEBHOOK
        );

        assertThatCode(validator::validateConfiguration).doesNotThrowAnyException();
    }
}
