package com.tomato.payment.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.TomatoException;
import com.tomato.payment.dto.PaymentWebhookEventRequest;
import com.tomato.payment.dto.WebhookAckResponse;
import com.tomato.payment.entity.PaymentWebhookEvent;
import com.tomato.payment.enums.WebhookAttemptOutcome;
import com.tomato.payment.enums.WebhookProcessingStatus;
import com.tomato.payment.exception.InvalidWebhookSignatureException;
import com.tomato.payment.exception.PaymentProcessingConflictException;
import com.tomato.payment.exception.WebhookPayloadConflictException;
import com.tomato.payment.security.WebhookSignatureService;
import com.tomato.payment.security.WebhookVerificationException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
public class PaymentWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);

    private final WebhookSignatureService signatureService;
    private final WebhookProcessingTxService txService;
    private final WebhookAttemptAuditService auditService;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public PaymentWebhookService(
            WebhookSignatureService signatureService,
            WebhookProcessingTxService txService,
            WebhookAttemptAuditService auditService,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this.signatureService = signatureService;
        this.txService = txService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    public WebhookAckResponse processWebhook(String signatureHeader, byte[] rawBody) {
        String payloadHash = computeSha256Hex(rawBody == null ? new byte[0] : rawBody);

        // 1. Verify raw-body HMAC signature and timestamp freshness BEFORE JSON parsing or DB writes.
        try {
            signatureService.verifySignature(signatureHeader, rawBody);
        } catch (WebhookVerificationException ex) {
            log.warn("Rejected payment webhook verification: outcome={}", ex.getOutcome());
            auditService.recordAttempt(null, null, payloadHash, ex.getOutcome(), ex.getMessage());
            throw new InvalidWebhookSignatureException(ex.getMessage());
        }

        // 2. Parse and validate webhook structure.
        PaymentWebhookEventRequest event = parseAndValidatePayload(rawBody, payloadHash);
        String eventId = event.id().trim();
        String eventType = event.type().trim();

        // 3. Check idempotency / replay / payload conflict against durable store.
        Optional<PaymentWebhookEvent> existing = txService.findExistingEvent(eventId);
        if (existing.isPresent()) {
            return resolveExistingEvent(existing.get(), eventId, eventType, payloadHash);
        }

        // 4. Atomically claim event ID and settle payment in isolated REQUIRES_NEW transaction.
        try {
            WebhookAckResponse ack = txService.claimAndProcessEvent(event, payloadHash);
            WebhookAttemptOutcome outcome = "IGNORED".equals(ack.status())
                    ? WebhookAttemptOutcome.IGNORED_EVENT_TYPE
                    : WebhookAttemptOutcome.PROCESSED;
            auditService.recordAttempt(eventId, eventType, payloadHash, outcome, ack.message());
            return ack;
        } catch (DataIntegrityViolationException ex) {
            Optional<PaymentWebhookEvent> committed = txService.findExistingEvent(eventId);
            if (committed.isPresent()) {
                return resolveExistingEvent(committed.get(), eventId, eventType, payloadHash);
            }
            String conflictMessage = "Payment conflict while settling order for webhook event";
            txService.recordFailedEventIfAbsent(eventId, eventType, payloadHash, conflictMessage);
            auditService.recordAttempt(
                    eventId, eventType, payloadHash, WebhookAttemptOutcome.PROCESSING_FAILED, conflictMessage
            );
            throw new PaymentProcessingConflictException(conflictMessage);
        } catch (TomatoException ex) {
            txService.recordFailedEventIfAbsent(eventId, eventType, payloadHash, ex.getMessage());
            auditService.recordAttempt(
                    eventId, eventType, payloadHash, WebhookAttemptOutcome.PROCESSING_FAILED, ex.getMessage()
            );
            throw ex;
        }
    }

    private WebhookAckResponse resolveExistingEvent(
            PaymentWebhookEvent existing,
            String eventId,
            String eventType,
            String payloadHash
    ) {
        if (!existing.getPayloadHash().equals(payloadHash)) {
            String message = "Security conflict: webhook event ID reused with a different payload";
            log.warn("Detected webhook payload conflict for eventId={}", eventId);
            auditService.recordAttempt(
                    eventId, eventType, payloadHash, WebhookAttemptOutcome.PAYLOAD_CONFLICT, message
            );
            throw new WebhookPayloadConflictException(message);
        }

        if (existing.getProcessingStatus() == WebhookProcessingStatus.FAILED) {
            String message = "Webhook event previously failed validation: " + existing.getFailureReason();
            auditService.recordAttempt(
                    eventId, eventType, payloadHash, WebhookAttemptOutcome.PROCESSING_FAILED, message
            );
            throw new PaymentProcessingConflictException(message);
        }

        auditService.recordAttempt(
                eventId,
                eventType,
                payloadHash,
                WebhookAttemptOutcome.DUPLICATE_ACKNOWLEDGED,
                "Duplicate webhook event acknowledged"
        );
        return new WebhookAckResponse(
                true,
                true,
                eventId,
                existing.getEventType(),
                existing.getProcessingStatus().name(),
                "Duplicate webhook event acknowledged without reprocessing"
        );
    }

    private PaymentWebhookEventRequest parseAndValidatePayload(byte[] rawBody, String payloadHash) {
        if (rawBody == null || rawBody.length == 0) {
            auditService.recordAttempt(
                    null, null, payloadHash, WebhookAttemptOutcome.VALIDATION_FAILED, "Empty webhook body"
            );
            throw new BadRequestException("Webhook request body must not be empty");
        }

        PaymentWebhookEventRequest event;
        try {
            event = objectMapper.readValue(rawBody, PaymentWebhookEventRequest.class);
        } catch (IOException ex) {
            auditService.recordAttempt(
                    null, null, payloadHash, WebhookAttemptOutcome.VALIDATION_FAILED, "Malformed webhook JSON"
            );
            throw new BadRequestException("Malformed webhook JSON payload");
        }

        Set<ConstraintViolation<PaymentWebhookEventRequest>> violations = validator.validate(event);
        if (!violations.isEmpty()) {
            String safeEventId = event.id();
            String safeType = event.type();
            auditService.recordAttempt(
                    safeEventId, safeType, payloadHash, WebhookAttemptOutcome.VALIDATION_FAILED, "Bean validation failed"
            );
            throw new ConstraintViolationException(violations);
        }
        return event;
    }

    private String computeSha256Hex(byte[] rawBody) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawBody));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
