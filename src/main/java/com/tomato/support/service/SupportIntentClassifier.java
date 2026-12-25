package com.tomato.support.service;

import com.tomato.support.enums.SupportIntent;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class SupportIntentClassifier {

    public ClassificationResult classify(String question) {
        if (question == null || question.isBlank()) {
            return new ClassificationResult(SupportIntent.UNKNOWN, false);
        }
        String q = question.toLowerCase(Locale.ROOT);

        boolean asksAboutRiderAssignment = containsAny(
                q, "rider assigned", "driver assigned", "assigned a rider", "assigned yet",
                "has my rider", "who is my rider", "have a rider", "find a rider"
        );

        if (containsAny(q, "why is", "late", "delay", "delayed", "taking so long", "so slow", "stuck", "overdue", "wait")) {
            return new ClassificationResult(SupportIntent.DELAY_REASON, true);
        }
        if (containsAny(q, "when will", "eta", "arrive", "arrival", "how long", "how many minutes", "time left", "reach")) {
            return new ClassificationResult(SupportIntent.ETA_QUERY, false);
        }
        if (containsAny(q, "where is", "location", "track", "map", "how far", "on the way", "coordinates")) {
            return new ClassificationResult(SupportIntent.ORDER_LOCATION, asksAboutRiderAssignment);
        }
        if (asksAboutRiderAssignment || containsAny(q, "status", "stage", "prepared", "ready", "picked up", "delivered", "cancelled", "accepted", "placed", "update")) {
            return new ClassificationResult(SupportIntent.ORDER_STATUS, asksAboutRiderAssignment);
        }
        return new ClassificationResult(SupportIntent.UNKNOWN, false);
    }

    private boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    public record ClassificationResult(SupportIntent intent, boolean includeDispatchHistory) {
    }
}
