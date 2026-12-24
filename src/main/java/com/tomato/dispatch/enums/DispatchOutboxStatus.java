package com.tomato.dispatch.enums;

public enum DispatchOutboxStatus {
    PENDING,
    PROCESSING,
    PROCESSED,
    DEAD_LETTER
}
