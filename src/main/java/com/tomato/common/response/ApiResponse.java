package com.tomato.common.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.tomato.common.enums.ErrorCode;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
        boolean success,
        T data,
        ApiError error,
        Instant timestamp
) {
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(true, data, null, Instant.now());
    }

    public static ApiResponse<Void> failure(ErrorCode code, String message, List<FieldErrorDetail> details, String path) {
        return new ApiResponse<>(false, null, ApiError.of(code, message, details, path), null);
    }

    public static ApiResponse<Void> failure(ErrorCode code, String message, String path) {
        return failure(code, message, List.of(), path);
    }
}
