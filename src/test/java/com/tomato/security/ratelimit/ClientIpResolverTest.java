package com.tomato.security.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    @Test
    void ignoresXForwardedForWhenTrustForwardedHeadersIsFalse() {
        ClientIpResolver resolver = new ClientIpResolver(RateLimitProperties.defaults());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-For", "203.0.113.9");

        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.5");
    }

    @Test
    void usesRightmostHopWhenBehindTrustedProxyAndIgnoresClientSpoofPrefix() {
        RateLimitProperties props = new RateLimitProperties(
                true, "tomato:rl", true, 1, null, null, null, null, null, null, null
        );
        ClientIpResolver resolver = new ClientIpResolver(props);

        MockHttpServletRequest spoofed = new MockHttpServletRequest("POST", "/api/auth/login");
        spoofed.setRemoteAddr("10.0.0.5");
        spoofed.addHeader("X-Forwarded-For", "198.51.100.42, 203.0.113.7");

        assertThat(resolver.resolve(spoofed)).isEqualTo("203.0.113.7");
    }

    @Test
    void fallsBackToRemoteAddrWhenForwardedIpIsInvalid() {
        RateLimitProperties props = new RateLimitProperties(
                true, "tomato:rl", true, 1, null, null, null, null, null, null, null
        );
        ClientIpResolver resolver = new ClientIpResolver(props);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("10.0.0.8");
        request.addHeader("X-Forwarded-For", "not-an-ip;drop");

        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.8");
    }
}
