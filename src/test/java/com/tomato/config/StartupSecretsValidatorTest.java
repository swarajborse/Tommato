package com.tomato.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.admin.bootstrap.AdminBootstrapProperties;
import com.tomato.security.jwt.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class StartupSecretsValidatorTest {

    private static final String VALID_SECRET = "prod-grade-cryptographic-secret-key-at-least-32-bytes";

    @Test
    void shouldFailWhenJwtSecretIsMissingOrTooShort() {
        MockEnvironment env = new MockEnvironment();
        StartupSecretsValidator blankValidator = new StartupSecretsValidator(
                env,
                new JwtProperties("", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", "")
        );
        StartupSecretsValidator shortValidator = new StartupSecretsValidator(
                env,
                new JwtProperties("too-short", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", "")
        );

        assertThatThrownBy(blankValidator::validateConfiguration).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(shortValidator::validateConfiguration).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldFailInProdWhenRequiredSecretsAreMissingOrPlaceholder() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.datasource.password", "dbpass");
        prodEnv.setActiveProfiles("prod");

        StartupSecretsValidator placeholderJwt = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties("replace-with-a-cryptographically-secure-secret-at-least-32-chars", 3600000L, "tomato-live"),
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin")
        );
        assertThatThrownBy(placeholderJwt::validateConfiguration).isInstanceOf(IllegalStateException.class);

        StartupSecretsValidator missingAdmin = new StartupSecretsValidator(
                prodEnv,
                new JwtProperties(VALID_SECRET, 3600000L, "tomato-live"),
                new AdminBootstrapProperties("", "", "Admin")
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
                new AdminBootstrapProperties("admin@tomato.io", "AdminStrong123", "Admin")
        );

        assertThatCode(validator::validateConfiguration).doesNotThrowAnyException();
    }
}
