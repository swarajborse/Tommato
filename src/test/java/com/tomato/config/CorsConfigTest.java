package com.tomato.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

class CorsConfigTest {

    private final SecurityConfig securityConfig = new SecurityConfig(null, null, null);

    @Test
    void trimsNormalizesAndDeduplicatesAllowedOrigins() {
        CorsProperties props = new CorsProperties(List.of(
                " https://tomato-live.vercel.app/ ",
                "",
                "https://tomato-live.vercel.app"
        ));
        assertThat(props.allowedOrigins()).containsExactly("https://tomato-live.vercel.app");
    }

    @Test
    void rejectsWildcardOrigin() {
        assertThatThrownBy(() -> new CorsProperties(List.of("*")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("wildcard");
    }

    @Test
    void registersNoCorsMappingsWhenAllowlistEmpty() {
        CorsConfigurationSource source = securityConfig.corsConfigurationSource(new CorsProperties(List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        assertThat(source.getCorsConfiguration(request)).isNull();
    }

    @Test
    void allowsConfiguredOriginWithRequiredJwtAndSseHeaders() {
        CorsProperties props = new CorsProperties(List.of("https://tomato-live.vercel.app"));
        CorsConfigurationSource source = securityConfig.corsConfigurationSource(props);

        MockHttpServletRequest apiRequest = new MockHttpServletRequest("OPTIONS", "/api/orders/123/track");
        CorsConfiguration config = source.getCorsConfiguration(apiRequest);

        assertThat(config).isNotNull();
        assertThat(config.getAllowedOrigins()).containsExactly("https://tomato-live.vercel.app");
        assertThat(config.getAllowCredentials()).isFalse();
        assertThat(config.getAllowedHeaders()).contains("Authorization", "Idempotency-Key", "Last-Event-ID", "Content-Type");
        assertThat(config.getExposedHeaders()).contains(
                "Content-Type",
                "Cache-Control",
                "Retry-After",
                "X-RateLimit-Limit",
                "X-RateLimit-Remaining"
        );
        assertThat(config.checkOrigin("https://tomato-live.vercel.app")).isEqualTo("https://tomato-live.vercel.app");
        assertThat(config.checkOrigin("https://evil.example.com")).isNull();
    }
}
