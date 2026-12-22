package com.tomato.security.authentication.dto;

import com.tomato.user.enums.Role;
import java.time.Instant;
import java.util.UUID;

public record AuthResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        Instant expiresAt,
        UUID userId,
        String name,
        String email,
        Role role
) {
}
