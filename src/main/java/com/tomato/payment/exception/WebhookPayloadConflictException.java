package com.tomato.payment.exception;

import com.tomato.common.enums.ErrorCode;
import com.tomato.common.exception.TomatoException;
import org.springframework.http.HttpStatus;

public class WebhookPayloadConflictException extends TomatoException {

    public WebhookPayloadConflictException(String message) {
        super(HttpStatus.CONFLICT, ErrorCode.WEBHOOK_PAYLOAD_CONFLICT, message);
    }
}
