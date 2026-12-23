package com.tomato.order.service;

import com.tomato.order.enums.PaymentEligibilityStatus;
import java.util.UUID;

/**
 * Integration boundary for Phase 3 Payment module.
 * Order acceptance (PLACED -> ACCEPTED) must verify payment eligibility through this port.
 */
public interface OrderPaymentEligibilityChecker {

    PaymentEligibilityStatus checkAcceptanceEligibility(UUID orderId);
}
