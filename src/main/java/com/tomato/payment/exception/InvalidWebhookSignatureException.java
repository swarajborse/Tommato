package com.tomato.payment.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class InvalidWebhookSignatureException extends TomatoException {

    public InvalidWebhookSignatureException(String message) {
        super(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_WEBHOOK_SIGNATURE, message);
    }
}
