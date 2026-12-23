package com.tomato.order.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class InvalidOrderStateTransitionException extends TomatoException {

    public InvalidOrderStateTransitionException(String message) {
        super(HttpStatus.CONFLICT, ErrorCode.INVALID_ORDER_STATE, message);
    }
}
