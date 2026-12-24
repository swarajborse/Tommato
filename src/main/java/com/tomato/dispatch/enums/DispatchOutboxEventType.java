package com.tomato.dispatch.enums;

public enum DispatchOutboxEventType {
    ORDER_READY,
    OFFER_EXPIRED,
    OFFER_REJECTED,
    WORKFLOW_RETRY
}
