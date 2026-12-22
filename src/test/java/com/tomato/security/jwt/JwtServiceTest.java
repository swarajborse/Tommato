package com.tomato.security.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class JwtServiceTest {

    private static final String TEST_SECRET = "tomato-unit-test-signing-key-with-more-than-32-bytes-012345";

    @Test
    void shouldRejectShortOrMissingSecret() {
        assertThatThrownBy(() -> new JwtService(new JwtProperties("too-short", 3600000L, "tomato-live")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtService(new JwtProperties("", 3600000L, "tomato-live")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldGenerateAndValidateJwtClaims() {
        JwtService jwtService = new JwtService(new JwtProperties(TEST_SECRET, 3600000L, "tomato-live"));
        User user = new User("Alice", "alice@example.com", "hashed", Role.CUSTOMER, "9876543210");
        UUID userId = UUID.randomUUID();
        ReflectionTestUtils.setField(user, "id", userId);

        String token = jwtService.generateToken(UserPrincipal.from(user));
        JwtClaims claims = jwtService.parseAndValidate(token);

        assertThat(claims.userId()).isEqualTo(userId);
        assertThat(claims.email()).isEqualTo("alice@example.com");
        assertThat(claims.role()).isEqualTo(Role.CUSTOMER);
        assertThat(claims.expiresAt()).isAfter(Instant.now());
    }

    @Test
    void shouldRejectTamperedAndMalformedTokens() {
        JwtService jwtService = new JwtService(new JwtProperties(TEST_SECRET, 3600000L, "tomato-live"));
        JwtService otherKeyService = new JwtService(
                new JwtProperties("different-signing-key-with-at-least-32-bytes-999999", 3600000L, "tomato-live")
        );

        User user = new User("Bob", "bob@example.com", "hashed", Role.RIDER, "9876543210");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());

        String signedWithWrongKey = otherKeyService.generateToken(UserPrincipal.from(user));

        assertThatThrownBy(() -> jwtService.parseAndValidate(signedWithWrongKey))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> jwtService.parseAndValidate("not.a.valid.jwt"))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void shouldRejectExpiredToken() {
        JwtService jwtService = new JwtService(new JwtProperties(TEST_SECRET, 3600000L, "tomato-live"));
        String expiredToken = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .issuer("tomato-live")
                .issuedAt(Date.from(Instant.now().minusSeconds(120)))
                .expiration(Date.from(Instant.now().minusSeconds(60)))
                .claim("email", "expired@example.com")
                .claim("role", "CUSTOMER")
                .signWith(Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();

        assertThatThrownBy(() -> jwtService.parseAndValidate(expiredToken))
                .isInstanceOf(ExpiredJwtException.class);
    }
}
