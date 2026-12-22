package com.tomato.security.authentication.dto;

import com.tomato.user.enums.Role;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "Name must not be blank")
        @Size(min = 2, max = 120, message = "Name must be between 2 and 120 characters")
        String name,

        @NotBlank(message = "Email must not be blank")
        @Email(regexp = "^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$", message = "Email must be a valid address")
        @Size(max = 255, message = "Email must not exceed 255 characters")
        String email,

        @NotBlank(message = "Password must not be blank")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        @Pattern(
                regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).+$",
                message = "Password must include at least one uppercase letter, one lowercase letter, and one digit"
        )
        String password,

        @NotBlank(message = "Phone number must not be blank")
        @Pattern(
                regexp = "^(\\+[1-9]\\d{7,14}|[1-9]\\d{9,14})$",
                message = "Phone number must be 10 to 15 digits or valid E.164 format"
        )
        String phone,

        @NotNull(message = "Role is required")
        Role role,

        @Size(min = 2, max = 150, message = "Restaurant name must be between 2 and 150 characters")
        String restaurantName,

        @Size(max = 500, message = "Address must not exceed 500 characters")
        String address,

        @DecimalMin(value = "-90.0", message = "Latitude must be >= -90.0")
        @DecimalMax(value = "90.0", message = "Latitude must be <= 90.0")
        Double latitude,

        @DecimalMin(value = "-180.0", message = "Longitude must be >= -180.0")
        @DecimalMax(value = "180.0", message = "Longitude must be <= 180.0")
        Double longitude,

        @Positive(message = "Rider capacity must be positive")
        @Max(value = 50, message = "Rider capacity must not exceed 50")
        Integer capacity
) {
}
