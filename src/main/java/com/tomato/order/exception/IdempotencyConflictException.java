package com.tomato.order.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class IdempotencyConflictException extends TomatoException {

    public IdempotencyConflictException(String message) {
        super(HttpStatus.CONFLICT, ErrorCode.IDEMPOTENCY_CONFLICT, message);
    }
}
