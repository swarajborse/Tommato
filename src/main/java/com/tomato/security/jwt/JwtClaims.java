package com.tomato.security.jwt;

import com.tomato.user.enums.Role;
import java.time.Instant;
import java.util.UUID;

public record JwtClaims(
        UUID userId,
        String email,
        Role role,
        Instant expiresAt
) {
}
