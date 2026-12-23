package com.tomato.order.enums;

public enum PaymentEligibilityStatus {
    PAID,
    PENDING,
    FAILED,
    NOT_FOUND;

    public boolean isEligibleForAcceptance() {
        return this == PAID;
    }
}
