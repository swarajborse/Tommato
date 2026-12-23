package com.tomato.payment.repository;

import com.tomato.payment.entity.PaymentWebhookAttempt;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentWebhookAttemptRepository extends JpaRepository<PaymentWebhookAttempt, UUID> {

    List<PaymentWebhookAttempt> findByProviderEventIdOrderByCreatedAtAsc(String providerEventId);
}
