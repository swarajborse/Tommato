package com.tomato.payment.webhook;

import com.tomato.payment.entity.PaymentWebhookAttempt;
import com.tomato.payment.enums.WebhookAttemptOutcome;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WebhookAttemptAuditService {

    private static final int MAX_DETAILS_LENGTH = 500;
    private static final int MAX_EVENT_ID_LENGTH = 128;
    private static final int MAX_EVENT_TYPE_LENGTH = 100;

    private final PaymentWebhookAttemptRepository attemptRepository;

    public WebhookAttemptAuditService(PaymentWebhookAttemptRepository attemptRepository) {
        this.attemptRepository = attemptRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAttempt(
            String providerEventId,
            String eventType,
            String payloadHash,
            WebhookAttemptOutcome outcome,
            String details
    ) {
        attemptRepository.save(new PaymentWebhookAttempt(
                truncate(providerEventId, MAX_EVENT_ID_LENGTH),
                truncate(eventType, MAX_EVENT_TYPE_LENGTH),
                payloadHash,
                outcome,
                truncate(details, MAX_DETAILS_LENGTH)
        ));
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
