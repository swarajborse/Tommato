package com.tomato.common.exception;

import com.tomato.common.enums.ErrorCode;
import org.springframework.http.HttpStatus;

public class ServiceUnavailableException extends TomatoException {

    public ServiceUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVICE_UNAVAILABLE, message);
    }
}
