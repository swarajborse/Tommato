package com.tomato.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateUserProfileRequest(
        @NotBlank(message = "Name must not be blank")
        @Size(min = 2, max = 120, message = "Name must be between 2 and 120 characters")
        String name,

        @NotBlank(message = "Phone number must not be blank")
        @Size(min = 8, max = 20, message = "Phone number must be between 8 and 20 characters")
        String phone
) {
}
