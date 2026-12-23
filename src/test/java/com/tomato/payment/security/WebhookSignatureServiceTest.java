package com.tomato.payment.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.payment.enums.WebhookAttemptOutcome;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class WebhookSignatureServiceTest {

    private static final String TEST_SECRET = "test-webhook-signing-secret-2026";
    private static final Instant FIXED_NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final WebhookSignatureService service = new WebhookSignatureService(
            new PaymentWebhookProperties(TEST_SECRET, 300L),
            FIXED_CLOCK
    );

    @Test
    void shouldFailConstructionWhenSecretMissingOrToleranceNonPositive() {
        assertThatThrownBy(() -> new WebhookSignatureService(new PaymentWebhookProperties(" ", 300L), FIXED_CLOCK))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new WebhookSignatureService(new PaymentWebhookProperties(TEST_SECRET, 0L), FIXED_CLOCK))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldAcceptValidIndependentHmacSha256Signature() throws Exception {
        byte[] rawBody = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"550e8400-e29b-41d4-a716-446655440000\",\"amount\":600.00}}"
                .getBytes(StandardCharsets.UTF_8);
        long ts = FIXED_NOW.getEpochSecond();
        String expectedSig = hmacSha256Hex(TEST_SECRET, ts, rawBody);
        String header = "t=" + ts + ",v1=" + expectedSig;

        long verifiedTs = service.verifySignature(header, rawBody);

        assertThat(verifiedTs).isEqualTo(ts);
        assertThat(service.computeHeaderValue(ts, rawBody)).isEqualTo(header);
    }

    @Test
    void shouldAcceptToleranceBoundaryTimestampsAndUppercaseHex() throws Exception {
        byte[] rawBody = "{\"id\":\"evt_bound\"}".getBytes(StandardCharsets.UTF_8);
        long pastBoundary = FIXED_NOW.getEpochSecond() - 300L;
        long futureBoundary = FIXED_NOW.getEpochSecond() + 300L;

        String pastHeader = "v1=" + hmacSha256Hex(TEST_SECRET, pastBoundary, rawBody).toUpperCase() + ", t=" + pastBoundary;
        String futureHeader = "t=" + futureBoundary + ",v1=" + hmacSha256Hex(TEST_SECRET, futureBoundary, rawBody);

        assertThat(service.verifySignature(pastHeader, rawBody)).isEqualTo(pastBoundary);
        assertThat(service.verifySignature(futureHeader, rawBody)).isEqualTo(futureBoundary);
    }

    @Test
    void shouldRejectMissingOrBlankSignatureHeader() {
        byte[] rawBody = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);

        assertVerificationFailure(null, rawBody, WebhookAttemptOutcome.SIGNATURE_MISSING);
        assertVerificationFailure("", rawBody, WebhookAttemptOutcome.SIGNATURE_MISSING);
        assertVerificationFailure("   ", rawBody, WebhookAttemptOutcome.SIGNATURE_MISSING);
    }

    @Test
    void shouldRejectMalformedHeadersAndInvalidHex() {
        byte[] rawBody = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
        long ts = FIXED_NOW.getEpochSecond();
        String validHex = "a".repeat(64);

        assertVerificationFailure("invalidheader", rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=" + ts, rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("v1=" + validHex, rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=-10,v1=" + validHex, rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=abc,v1=" + validHex, rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=" + ts + ",v1=zzzz", rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=" + ts + ",v1=" + "a".repeat(62), rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=" + ts + ",t=" + ts + ",v1=" + validHex, rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
        assertVerificationFailure("t=" + ts + ",v1=" + validHex + ",v1=" + validHex, rawBody, WebhookAttemptOutcome.SIGNATURE_MALFORMED);
    }

    @Test
    void shouldRejectModifiedBodyWrongSecretAndTamperedDigest() throws Exception {
        byte[] originalBody = "{\"id\":\"evt_1\",\"amount\":600.00}".getBytes(StandardCharsets.UTF_8);
        byte[] modifiedWhitespaceBody = "{\"id\":\"evt_1\", \"amount\":600.00}".getBytes(StandardCharsets.UTF_8);
        long ts = FIXED_NOW.getEpochSecond();

        String validHeader = service.computeHeaderValue(ts, originalBody);
        assertVerificationFailure(validHeader, modifiedWhitespaceBody, WebhookAttemptOutcome.SIGNATURE_INVALID);

        String wrongSecretHeader = "t=" + ts + ",v1=" + hmacSha256Hex("wrong-secret", ts, originalBody);
        assertVerificationFailure(wrongSecretHeader, originalBody, WebhookAttemptOutcome.SIGNATURE_INVALID);

        String validHex = hmacSha256Hex(TEST_SECRET, ts, originalBody);
        char flipped = validHex.charAt(0) == 'a' ? 'b' : 'a';
        String tamperedHeader = "t=" + ts + ",v1=" + flipped + validHex.substring(1);
        assertVerificationFailure(tamperedHeader, originalBody, WebhookAttemptOutcome.SIGNATURE_INVALID);
    }

    @Test
    void shouldRejectExpiredAndFutureTimestampsOutsideTolerance() throws Exception {
        byte[] rawBody = "{\"id\":\"evt_exp\"}".getBytes(StandardCharsets.UTF_8);
        long expiredTs = FIXED_NOW.getEpochSecond() - 301L;
        long futureTs = FIXED_NOW.getEpochSecond() + 301L;

        String expiredHeader = "t=" + expiredTs + ",v1=" + hmacSha256Hex(TEST_SECRET, expiredTs, rawBody);
        String futureHeader = "t=" + futureTs + ",v1=" + hmacSha256Hex(TEST_SECRET, futureTs, rawBody);

        assertVerificationFailure(expiredHeader, rawBody, WebhookAttemptOutcome.TIMESTAMP_EXPIRED);
        assertVerificationFailure(futureHeader, rawBody, WebhookAttemptOutcome.TIMESTAMP_FUTURE);
    }

    private void assertVerificationFailure(String header, byte[] rawBody, WebhookAttemptOutcome expectedOutcome) {
        assertThatThrownBy(() -> service.verifySignature(header, rawBody))
                .isInstanceOf(WebhookVerificationException.class)
                .satisfies(ex -> assertThat(((WebhookVerificationException) ex).getOutcome())
                        .isEqualTo(expectedOutcome));
    }

    private String hmacSha256Hex(String secret, long ts, byte[] rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((ts + ".").getBytes(StandardCharsets.UTF_8));
        mac.update(rawBody);
        return HexFormat.of().formatHex(mac.doFinal());
    }
}
