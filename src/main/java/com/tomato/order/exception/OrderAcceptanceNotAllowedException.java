package com.tomato.order.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class OrderAcceptanceNotAllowedException extends TomatoException {

    public OrderAcceptanceNotAllowedException(String message) {
        super(HttpStatus.CONFLICT, ErrorCode.PAYMENT_REQUIRED, message);
    }
}
