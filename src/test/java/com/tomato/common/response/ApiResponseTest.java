package com.tomato.common.response;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.common.enums.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApiResponseTest {

    @Test
    void shouldConstructSuccessEnvelopeWithTimestamp() {
        ApiResponse<String> response = ApiResponse.success("ok");

        assertThat(response.success()).isTrue();
        assertThat(response.data()).isEqualTo("ok");
        assertThat(response.error()).isNull();
        assertThat(response.timestamp()).isNotNull();
    }

    @Test
    void shouldConstructFailureEnvelopeWithErrorDetails() {
        ApiResponse<Void> response = ApiResponse.failure(
                ErrorCode.VALIDATION_ERROR,
                "Invalid request",
                List.of(new FieldErrorDetail("email", "must be a well-formed email address")),
                "/api/auth/register"
        );

        assertThat(response.success()).isFalse();
        assertThat(response.data()).isNull();
        assertThat(response.timestamp()).isNull();
        assertThat(response.error()).isNotNull();
        assertThat(response.error().code()).isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThat(response.error().path()).isEqualTo("/api/auth/register");
        assertThat(response.error().details()).hasSize(1);
    }
}
