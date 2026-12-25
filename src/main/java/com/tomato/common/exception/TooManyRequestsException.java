package com.tomato.common.exception;

import com.tomato.common.enums.ErrorCode;
import org.springframework.http.HttpStatus;

public class TooManyRequestsException extends TomatoException {

    public TooManyRequestsException(String message) {
        super(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.TOO_MANY_REQUESTS, message);
    }
}
