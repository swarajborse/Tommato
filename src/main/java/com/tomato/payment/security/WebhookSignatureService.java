package com.tomato.payment.security;

import com.tomato.payment.enums.WebhookAttemptOutcome;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class WebhookSignatureService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile("^\\d{1,19}$");
    private static final Pattern HEX_SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    private final PaymentWebhookProperties properties;
    private final Clock clock;
    private final SecretKeySpec secretKeySpec;

    public WebhookSignatureService(PaymentWebhookProperties properties, Clock clock) {
        if (!StringUtils.hasText(properties.secret())) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET must be configured");
        }
        if (properties.toleranceSeconds() <= 0) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_TOLERANCE_SECONDS must be positive");
        }
        this.properties = properties;
        this.clock = clock;
        this.secretKeySpec = new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
    }

    public long verifySignature(String signatureHeader, byte[] rawBody) {
        if (!StringUtils.hasText(signatureHeader)) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.SIGNATURE_MISSING,
                    "Missing webhook X-Signature header"
            );
        }

        ParsedSignature parsed = parseHeader(signatureHeader);
        validateTimestampFreshness(parsed.timestampSeconds());

        byte[] expectedHmac = computeHmac(parsed.rawTimestamp(), rawBody);
        if (!MessageDigest.isEqual(expectedHmac, parsed.signatureBytes())) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.SIGNATURE_INVALID,
                    "Webhook signature verification failed"
            );
        }

        return parsed.timestampSeconds();
    }

    public String computeHeaderValue(long timestampSeconds, byte[] rawBody) {
        String ts = Long.toString(timestampSeconds);
        byte[] hmac = computeHmac(ts, rawBody);
        return "t=" + ts + ",v1=" + HexFormat.of().formatHex(hmac);
    }

    private ParsedSignature parseHeader(String header) {
        String[] parts = header.split(",");
        String timestampStr = null;
        String v1Hex = null;

        for (String part : parts) {
            String trimmed = part.trim();
            int eqIdx = trimmed.indexOf('=');
            if (eqIdx <= 0 || eqIdx == trimmed.length() - 1) {
                throw new WebhookVerificationException(
                        WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                        "Malformed webhook X-Signature header"
                );
            }
            String key = trimmed.substring(0, eqIdx).trim();
            String value = trimmed.substring(eqIdx + 1).trim();

            if ("t".equals(key)) {
                if (timestampStr != null) {
                    throw new WebhookVerificationException(
                            WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                            "Duplicate timestamp in X-Signature header"
                    );
                }
                timestampStr = value;
            } else if ("v1".equals(key)) {
                if (v1Hex != null) {
                    throw new WebhookVerificationException(
                            WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                            "Duplicate v1 signature in X-Signature header"
                    );
                }
                v1Hex = value;
            }
        }

        if (timestampStr == null || v1Hex == null || !TIMESTAMP_PATTERN.matcher(timestampStr).matches()) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                    "Invalid X-Signature header format; expected t=<unix_seconds>,v1=<hex_hmac>"
            );
        }
        if (!HEX_SHA256_PATTERN.matcher(v1Hex).matches()) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                    "Malformed hexadecimal v1 signature"
            );
        }

        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestampStr);
        } catch (NumberFormatException ex) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                    "Invalid webhook timestamp value"
            );
        }

        byte[] signatureBytes;
        try {
            signatureBytes = HexFormat.of().parseHex(v1Hex);
        } catch (IllegalArgumentException ex) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.SIGNATURE_MALFORMED,
                    "Invalid hexadecimal encoding in v1 signature"
            );
        }

        return new ParsedSignature(timestampStr, timestampSeconds, signatureBytes);
    }

    private void validateTimestampFreshness(long timestampSeconds) {
        long nowSeconds = Instant.now(clock).getEpochSecond();
        long tolerance = properties.toleranceSeconds();

        if (nowSeconds - timestampSeconds > tolerance) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.TIMESTAMP_EXPIRED,
                    "Webhook signature timestamp has expired"
            );
        }
        if (timestampSeconds - nowSeconds > tolerance) {
            throw new WebhookVerificationException(
                    WebhookAttemptOutcome.TIMESTAMP_FUTURE,
                    "Webhook signature timestamp is too far in the future"
            );
        }
    }

    private byte[] computeHmac(String rawTimestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(secretKeySpec);
            mac.update((rawTimestamp + ".").getBytes(StandardCharsets.UTF_8));
            if (rawBody != null && rawBody.length > 0) {
                mac.update(rawBody);
            }
            return mac.doFinal();
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Failed to compute webhook HMAC-SHA256 signature", ex);
        }
    }

    private record ParsedSignature(String rawTimestamp, long timestampSeconds, byte[] signatureBytes) {
    }
}
