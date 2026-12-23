package com.tomato.payment.service;

import com.tomato.order.entity.Order;
import com.tomato.payment.dto.PaymentInitiationResult;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.repository.PaymentRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mock payment provider simulating payment initiation only.
 * Payment success must strictly be established through a verified webhook event.
 */
@Component
public class MockPaymentProvider implements PaymentProvider {

    public static final String PROVIDER_NAME = "MOCK";

    private final PaymentRepository paymentRepository;

    public MockPaymentProvider(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    @Override
    public PaymentInitiationResult initiatePayment(Order order) {
        String providerReference = "mock_pay_" + UUID.randomUUID();
        return new PaymentInitiationResult(PROVIDER_NAME, providerReference);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PaymentStatus> getPaymentStatus(UUID orderId) {
        return paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId)
                .map(Payment::getStatus);
    }
}
