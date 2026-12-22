package com.tomato.user.dto;

import com.tomato.common.validation.ValidPhoneNumber;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Editable profile fields for the authenticated user (role cannot be modified)")
public record UpdateUserProfileRequest(
        @Schema(example = "Updated Customer Name")
        @NotBlank(message = "Name must not be blank")
        @Size(min = 2, max = 120, message = "Name must be between 2 and 120 characters")
        String name,

        @Schema(example = "9876543210")
        @ValidPhoneNumber
        String phone
) {
}
