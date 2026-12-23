package com.tomato.payment.enums;

public enum PaymentStatus {
    PENDING,
    SUCCEEDED,
    FAILED;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED;
    }
}
