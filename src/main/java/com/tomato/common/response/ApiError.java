package com.tomato.common.response;

import com.tomato.common.enums.ErrorCode;
import java.time.Instant;
import java.util.List;

public record ApiError(
        ErrorCode code,
        String message,
        List<FieldErrorDetail> details,
        Instant timestamp,
        String path
) {
    public static ApiError of(ErrorCode code, String message, List<FieldErrorDetail> details, String path) {
        return new ApiError(
                code,
                message,
                details == null ? List.of() : List.copyOf(details),
                Instant.now(),
                path
        );
    }
}
