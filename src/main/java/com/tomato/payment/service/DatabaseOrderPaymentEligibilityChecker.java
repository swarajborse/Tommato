package com.tomato.payment.service;

import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.service.OrderPaymentEligibilityChecker;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.repository.PaymentRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL-backed payment eligibility checker for Phase 2 order acceptance.
 * Only orders with a confirmed SUCCEEDED payment are eligible for restaurant/admin acceptance.
 */
@Service
public class DatabaseOrderPaymentEligibilityChecker implements OrderPaymentEligibilityChecker {

    private final PaymentRepository paymentRepository;

    public DatabaseOrderPaymentEligibilityChecker(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentEligibilityStatus checkAcceptanceEligibility(UUID orderId) {
        if (paymentRepository.existsByOrderIdAndStatus(orderId, PaymentStatus.SUCCEEDED)) {
            return PaymentEligibilityStatus.PAID;
        }
        Optional<Payment> latestPayment = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId);
        if (latestPayment.isEmpty()) {
            return PaymentEligibilityStatus.NOT_FOUND;
        }
        return switch (latestPayment.get().getStatus()) {
            case SUCCEEDED -> PaymentEligibilityStatus.PAID;
            case PENDING -> PaymentEligibilityStatus.PENDING;
            case FAILED -> PaymentEligibilityStatus.FAILED;
        };
    }
}
