package com.tomato.security.jwt;

import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.enums.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class JwtService {

    private static final int MIN_SECRET_BYTES = 32;

    private final JwtProperties properties;
    private final SecretKey signingKey;

    public JwtService(JwtProperties properties) {
        this.properties = properties;
        if (!StringUtils.hasText(properties.secret())
                || properties.secret().getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be configured and at least 32 bytes (256 bits) long");
        }
        this.signingKey = Keys.hmacShaKeyFor(properties.secret().getBytes(StandardCharsets.UTF_8));
    }

    public String generateToken(UserPrincipal principal) {
        Instant now = Instant.now();
        Instant expiry = now.plusMillis(properties.expirationMs());
        return Jwts.builder()
                .subject(principal.getId().toString())
                .issuer(properties.issuer())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .claim("email", principal.getEmail())
                .claim("role", principal.getRole().name())
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public JwtClaims parseAndValidate(String token) {
        var parser = Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(properties.issuer())
                .build();

        Claims claims = parser.parseSignedClaims(token).getPayload();

        String subject = claims.getSubject();
        String email = claims.get("email", String.class);
        String roleName = claims.get("role", String.class);
        Date expiration = claims.getExpiration();

        if (!StringUtils.hasText(subject) || !StringUtils.hasText(email)
                || !StringUtils.hasText(roleName) || expiration == null) {
            throw new IllegalArgumentException("JWT token is missing required claims");
        }

        UUID userId = UUID.fromString(subject);
        Role role = Role.valueOf(roleName);
        return new JwtClaims(userId, email, role, expiration.toInstant());
    }

    public long getExpirationSeconds() {
        return Math.max(1L, properties.expirationMs() / 1000L);
    }

    public Instant calculateExpirationInstant() {
        return Instant.now().plusMillis(properties.expirationMs());
    }
}
