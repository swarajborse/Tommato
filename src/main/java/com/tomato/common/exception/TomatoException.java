package com.tomato.common.exception;

import com.tomato.common.enums.ErrorCode;
import org.springframework.http.HttpStatus;

public abstract class TomatoException extends RuntimeException {

    private final HttpStatus status;
    private final ErrorCode errorCode;

    protected TomatoException(HttpStatus status, ErrorCode errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
