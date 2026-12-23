package com.tomato.payment.service;

import com.tomato.order.entity.Order;
import com.tomato.payment.dto.PaymentInitiationResult;
import com.tomato.payment.enums.PaymentStatus;
import java.util.Optional;
import java.util.UUID;

/**
 * Replaceable payment provider abstraction.
 * Initiates pending payments using server-side order totals without marking them paid prematurely.
 */
public interface PaymentProvider {

    String getProviderName();

    PaymentInitiationResult initiatePayment(Order order);

    Optional<PaymentStatus> getPaymentStatus(UUID orderId);
}
