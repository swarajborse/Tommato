package com.tomato.common.exception;

import com.tomato.common.enums.ErrorCode;
import org.springframework.http.HttpStatus;

public class BadRequestException extends TomatoException {

    public BadRequestException(String message) {
        super(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST, message);
    }
}
