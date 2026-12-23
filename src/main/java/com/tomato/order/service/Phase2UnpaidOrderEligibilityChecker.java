package com.tomato.order.service;

import com.tomato.order.enums.PaymentEligibilityStatus;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Phase 2 safe payment boundary.
 * Payment processing arrives in Phase 3; missing payment records must never be treated as paid.
 */
@Component
public class Phase2UnpaidOrderEligibilityChecker implements OrderPaymentEligibilityChecker {

    @Override
    public PaymentEligibilityStatus checkAcceptanceEligibility(UUID orderId) {
        return PaymentEligibilityStatus.NOT_FOUND;
    }
}
