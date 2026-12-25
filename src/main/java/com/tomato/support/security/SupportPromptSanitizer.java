package com.tomato.support.security;

import com.tomato.support.metrics.SupportMetrics;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class SupportPromptSanitizer {

    private static final List<String> INJECTION_MARKERS = List.of(
            "ignore previous",
            "ignore all instructions",
            "ignore prior",
            "disregard previous",
            "system prompt",
            "reveal your instructions",
            "developer message",
            "drop table",
            "execute sql",
            "select * from",
            "other customer",
            "another customer",
            "api key",
            "jwt secret",
            "bearer token",
            "http://",
            "https://",
            "<|im_start|>",
            "### system"
    );

    private final SupportMetrics metrics;

    public SupportPromptSanitizer(SupportMetrics metrics) {
        this.metrics = metrics;
    }

    public SanitizedQuestion sanitize(String rawQuestion, int maxLength) {
        if (rawQuestion == null) {
            return new SanitizedQuestion("", false);
        }
        StringBuilder cleaned = new StringBuilder(rawQuestion.length());
        for (int i = 0; i < rawQuestion.length(); i++) {
            char ch = rawQuestion.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t') {
                cleaned.append(' ');
            } else if (!Character.isISOControl(ch)) {
                cleaned.append(ch);
            }
        }
        String normalized = cleaned.toString().trim().replaceAll("\\s{2,}", " ");
        if (normalized.length() > maxLength) {
            normalized = normalized.substring(0, maxLength);
        }

        String lower = normalized.toLowerCase(Locale.ROOT);
        boolean suspicious = INJECTION_MARKERS.stream().anyMatch(lower::contains);
        if (suspicious) {
            metrics.recordPromptInjectionFlagged();
        }
        return new SanitizedQuestion(normalized, suspicious);
    }

    public record SanitizedQuestion(String text, boolean injectionSuspected) {
    }
}
