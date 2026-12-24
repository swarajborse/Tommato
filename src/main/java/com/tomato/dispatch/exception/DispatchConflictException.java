package com.tomato.dispatch.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class DispatchConflictException extends TomatoException {

    public DispatchConflictException(String message) {
        super(HttpStatus.CONFLICT, ErrorCode.DISPATCH_CONFLICT, message);
    }

    public DispatchConflictException(ErrorCode errorCode, String message) {
        super(HttpStatus.CONFLICT, errorCode, message);
    }
}
