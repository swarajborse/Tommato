package com.tomato.security.authentication.dto;

import com.tomato.common.validation.StrongPassword;
import com.tomato.common.validation.ValidPhoneNumber;
import com.tomato.user.enums.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@Schema(description = "Public registration payload for CUSTOMER, RESTAURANT, or RIDER accounts (ADMIN is prohibited)")
public record RegisterRequest(
        @Schema(example = "Test Customer")
        @NotBlank(message = "Name must not be blank")
        @Size(min = 2, max = 120, message = "Name must be between 2 and 120 characters")
        String name,

        @Schema(example = "customer@example.com")
        @NotBlank(message = "Email must not be blank")
        @Email(regexp = "^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$", message = "Email must be a valid address")
        @Size(max = 255, message = "Email must not exceed 255 characters")
        String email,

        @Schema(example = "StrongPassword123")
        @StrongPassword
        String password,

        @Schema(example = "9876543210")
        @ValidPhoneNumber
        String phone,

        @Schema(example = "CUSTOMER", allowableValues = {"CUSTOMER", "RESTAURANT", "RIDER"})
        @NotNull(message = "Role is required")
        Role role,

        @Schema(description = "Optional restaurant display name when role is RESTAURANT", example = "Spice Hub")
        @Size(min = 2, max = 150, message = "Restaurant name must be between 2 and 150 characters")
        String restaurantName,

        @Schema(description = "Optional restaurant street address when role is RESTAURANT", example = "123 MG Road")
        @Size(max = 500, message = "Address must not exceed 500 characters")
        String address,

        @Schema(description = "Latitude between -90 and 90", example = "18.5204")
        @DecimalMin(value = "-90.0", message = "Latitude must be >= -90.0")
        @DecimalMax(value = "90.0", message = "Latitude must be <= 90.0")
        Double latitude,

        @Schema(description = "Longitude between -180 and 180", example = "73.8567")
        @DecimalMin(value = "-180.0", message = "Longitude must be >= -180.0")
        @DecimalMax(value = "180.0", message = "Longitude must be <= 180.0")
        Double longitude,

        @Schema(description = "Optional positive order capacity when role is RIDER", example = "3")
        @Positive(message = "Rider capacity must be positive")
        @Max(value = 50, message = "Rider capacity must not exceed 50")
        Integer capacity
) {
}
