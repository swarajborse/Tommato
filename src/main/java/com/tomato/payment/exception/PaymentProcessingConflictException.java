package com.tomato.payment.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class PaymentProcessingConflictException extends TomatoException {

    public PaymentProcessingConflictException(String message) {
        super(HttpStatus.CONFLICT, ErrorCode.PAYMENT_CONFLICT, message);
    }
}
