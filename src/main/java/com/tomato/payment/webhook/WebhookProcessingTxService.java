package com.tomato.payment.webhook;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.exception.InvalidOrderStateTransitionException;
import com.tomato.order.repository.OrderRepository;
import com.tomato.payment.dto.PaymentWebhookEventRequest;
import com.tomato.payment.dto.WebhookAckResponse;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.entity.PaymentWebhookEvent;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.enums.WebhookProcessingStatus;
import com.tomato.payment.exception.PaymentProcessingConflictException;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class WebhookProcessingTxService {

    private static final String EVENT_PAYMENT_SUCCEEDED = "payment.succeeded";
    private static final String EVENT_PAYMENT_FAILED = "payment.failed";
    private static final int MAX_FAILURE_REASON_LENGTH = 500;

    private final PaymentWebhookEventRepository webhookEventRepository;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final Clock clock;

    public WebhookProcessingTxService(
            PaymentWebhookEventRepository webhookEventRepository,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            Clock clock
    ) {
        this.webhookEventRepository = webhookEventRepository;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<PaymentWebhookEvent> findExistingEvent(String providerEventId) {
        return webhookEventRepository.findByProviderEventId(providerEventId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WebhookAckResponse claimAndProcessEvent(PaymentWebhookEventRequest request, String payloadHash) {
        String eventId = request.id().trim();
        String eventType = request.type().trim();

        PaymentWebhookEvent eventRecord = new PaymentWebhookEvent(
                eventId,
                eventType,
                payloadHash,
                WebhookProcessingStatus.PROCESSING
        );
        webhookEventRepository.saveAndFlush(eventRecord);

        if (EVENT_PAYMENT_SUCCEEDED.equals(eventType)) {
            processPaymentSucceeded(request.data());
            markProcessed(eventRecord);
            return new WebhookAckResponse(
                    true,
                    false,
                    eventId,
                    eventType,
                    WebhookProcessingStatus.PROCESSED.name(),
                    "Payment processed successfully"
            );
        }

        if (EVENT_PAYMENT_FAILED.equals(eventType)) {
            processPaymentFailed(request.data());
            markProcessed(eventRecord);
            return new WebhookAckResponse(
                    true,
                    false,
                    eventId,
                    eventType,
                    WebhookProcessingStatus.PROCESSED.name(),
                    "Payment failure recorded"
            );
        }

        // Unsupported event types are durably acknowledged without altering any payment or order status.
        markProcessed(eventRecord);
        return new WebhookAckResponse(
                true,
                false,
                eventId,
                eventType,
                "IGNORED",
                "Unsupported event type acknowledged without payment mutation"
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailedEventIfAbsent(
            String providerEventId,
            String eventType,
            String payloadHash,
            String failureReason
    ) {
        if (webhookEventRepository.findByProviderEventId(providerEventId).isPresent()) {
            return;
        }
        PaymentWebhookEvent failed = new PaymentWebhookEvent(
                providerEventId,
                eventType,
                payloadHash,
                WebhookProcessingStatus.FAILED
        );
        failed.setProcessedAt(Instant.now(clock));
        failed.setFailureReason(truncate(failureReason, MAX_FAILURE_REASON_LENGTH));
        webhookEventRepository.saveAndFlush(failed);
    }

    private void processPaymentSucceeded(PaymentWebhookEventRequest.PaymentWebhookData data) {
        Order order = lockOrderAndValidate(data.orderId());
        if (order.getStatus() != OrderStatus.PLACED) {
            throw new InvalidOrderStateTransitionException(
                    "Order is not in a payment-eligible state (status: " + order.getStatus() + ")"
            );
        }

        List<Payment> payments = lockPaymentsForOrder(order.getId());
        for (Payment p : payments) {
            if (p.getStatus() == PaymentStatus.SUCCEEDED) {
                throw new PaymentProcessingConflictException(
                        "Payment for this order has already succeeded through another event"
                );
            }
        }

        Payment targetPayment = findLatestPendingPaymentOrThrow(payments);
        validateAmountAndCurrency(order, targetPayment, data);

        if (StringUtils.hasText(data.providerPaymentId())) {
            targetPayment.setProviderPaymentId(data.providerPaymentId().trim());
        }
        targetPayment.setStatus(PaymentStatus.SUCCEEDED);
        targetPayment.setPaidAt(Instant.now(clock));
        paymentRepository.saveAndFlush(targetPayment);
    }

    private void processPaymentFailed(PaymentWebhookEventRequest.PaymentWebhookData data) {
        Order order = lockOrderAndValidate(data.orderId());
        List<Payment> payments = lockPaymentsForOrder(order.getId());
        for (Payment p : payments) {
            if (p.getStatus() == PaymentStatus.SUCCEEDED) {
                throw new PaymentProcessingConflictException("Cannot mark an already succeeded payment as FAILED");
            }
        }

        Payment targetPayment = findLatestPendingPaymentOrThrow(payments);
        validateAmountAndCurrency(order, targetPayment, data);

        if (StringUtils.hasText(data.providerPaymentId())) {
            targetPayment.setProviderPaymentId(data.providerPaymentId().trim());
        }
        targetPayment.setStatus(PaymentStatus.FAILED);
        paymentRepository.saveAndFlush(targetPayment);
    }

    private Order lockOrderAndValidate(UUID orderId) {
        // Always lock orders before payments (matches PaymentService.initiatePayment lock order) to prevent deadlocks.
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
    }

    private List<Payment> lockPaymentsForOrder(UUID orderId) {
        List<Payment> payments = paymentRepository.findByOrderIdForUpdate(orderId);
        if (payments.isEmpty()) {
            throw new ResourceNotFoundException("Payment record not found for order");
        }
        return payments;
    }

    private Payment findLatestPendingPaymentOrThrow(List<Payment> payments) {
        for (Payment p : payments) {
            if (p.getStatus() == PaymentStatus.PENDING) {
                return p;
            }
        }
        throw new PaymentProcessingConflictException(
                "No PENDING payment available (latest status: " + payments.get(0).getStatus() + ")"
        );
    }

    private void validateAmountAndCurrency(
            Order order,
            Payment payment,
            PaymentWebhookEventRequest.PaymentWebhookData data
    ) {
        BigDecimal webhookAmount = data.amount();
        if (payment.getAmount().compareTo(webhookAmount) != 0
                || order.getTotal().compareTo(webhookAmount) != 0) {
            throw new BadRequestException("Webhook payment amount does not match server order total");
        }
        if (!payment.getCurrency().equalsIgnoreCase(order.getCurrency())) {
            throw new BadRequestException("Payment currency does not match order currency");
        }
        if (StringUtils.hasText(data.currency())) {
            String webhookCurrency = data.currency().trim().toUpperCase(Locale.ROOT);
            if (!webhookCurrency.equals(payment.getCurrency().toUpperCase(Locale.ROOT))) {
                throw new BadRequestException("Webhook currency does not match order currency");
            }
        }
    }

    private void markProcessed(PaymentWebhookEvent eventRecord) {
        eventRecord.setProcessingStatus(WebhookProcessingStatus.PROCESSED);
        eventRecord.setProcessedAt(Instant.now(clock));
        webhookEventRepository.saveAndFlush(eventRecord);
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
