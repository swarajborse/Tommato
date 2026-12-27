package com.tomato.common.exception;

import com.tomato.common.enums.ErrorCode;
import org.springframework.http.HttpStatus;

public class TooManyRequestsException extends TomatoException {

    private final Long retryAfterSeconds;
    private final Integer rateLimit;
    private final Long rateLimitRemaining;

    public TooManyRequestsException(String message) {
        this(message, null, null, null);
    }

    public TooManyRequestsException(
            String message,
            Long retryAfterSeconds,
            Integer rateLimit,
            Long rateLimitRemaining
    ) {
        super(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.TOO_MANY_REQUESTS, message);
        this.retryAfterSeconds = retryAfterSeconds;
        this.rateLimit = rateLimit;
        this.rateLimitRemaining = rateLimitRemaining;
    }

    public Long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public Integer getRateLimit() {
        return rateLimit;
    }

    public Long getRateLimitRemaining() {
        return rateLimitRemaining;
    }
}
