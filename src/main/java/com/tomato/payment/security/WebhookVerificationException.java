package com.tomato.payment.security;

import com.tomato.payment.enums.WebhookAttemptOutcome;

public class WebhookVerificationException extends RuntimeException {

    private final WebhookAttemptOutcome outcome;

    public WebhookVerificationException(WebhookAttemptOutcome outcome, String message) {
        super(message);
        this.outcome = outcome;
    }

    public WebhookAttemptOutcome getOutcome() {
        return outcome;
    }
}
