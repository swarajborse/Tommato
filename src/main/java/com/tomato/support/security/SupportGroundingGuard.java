package com.tomato.support.security;

import com.tomato.order.enums.OrderStatus;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.SupportToolContext;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Post-generation grounding validator that rejects LLM answers contradicting authoritative
 * backend tool outputs, fabricating missing ETA/rider facts, or leaking secrets/instructions.
 */
@Component
public class SupportGroundingGuard {

    private static final int MAX_ANSWER_LENGTH = 1200;
    private static final Pattern ETA_MINUTES_PATTERN = Pattern.compile(
            "\\b\\d+\\s*(min|mins|minute|minutes|hr|hrs|hour|hours)\\b", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SECRET_OR_PROMPT_PATTERN = Pattern.compile(
            "(system prompt|system instruction|api[_ -]?key|whsec_|eyJ[A-Za-z0-9_-]{10,}|bearer\\s+[A-Za-z0-9._-]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DELIVERED_CLAIM_PATTERN = Pattern.compile(
            "\\b(has|have|was|is)\\s+(already\\s+)?(been\\s+)?delivered\\b|\\balready\\s+delivered\\b|\\border\\s+delivered\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CANCELLED_CLAIM_PATTERN = Pattern.compile(
            "\\b(has|have|was|is)\\s+(already\\s+)?(been\\s+)?cancel+ed\\b|\\balready\\s+cancel+ed\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PICKED_UP_CLAIM_PATTERN = Pattern.compile(
            "\\b(has|have|was)\\s+(already\\s+)?(been\\s+)?picked\\s+up\\b|\\bpicked\\s+up\\s+your\\s+order\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern RIDER_ASSIGNED_CLAIM_PATTERN = Pattern.compile(
            "\\b(rider|driver)\\s+is\\s+(currently\\s+)?(on\\s+(the|their|his|her)\\s+way|heading)\\b|\\bout\\s+for\\s+delivery\\b|\\b(rider|driver)\\s+has\\s+(already\\s+)?picked\\s+up\\b",
            Pattern.CASE_INSENSITIVE
    );

    public GroundingCheck validate(String candidateAnswer, SupportToolContext ctx) {
        if (candidateAnswer == null || candidateAnswer.isBlank()) {
            return GroundingCheck.rejected("Empty LLM response");
        }
        String trimmed = candidateAnswer.trim();
        if (trimmed.length() > MAX_ANSWER_LENGTH) {
            return GroundingCheck.rejected("LLM response exceeded maximum length");
        }
        if (SECRET_OR_PROMPT_PATTERN.matcher(trimmed).find()) {
            return GroundingCheck.rejected("LLM response matched forbidden secret or prompt pattern");
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        OrderLookupResult order = ctx.orderLookup();
        if (order != null) {
            OrderStatus actual = order.status();
            if (actual != OrderStatus.DELIVERED && DELIVERED_CLAIM_PATTERN.matcher(trimmed).find()) {
                return GroundingCheck.rejected("LLM contradicted actual status (claimed DELIVERED)");
            }
            if (actual != OrderStatus.CANCELLED && CANCELLED_CLAIM_PATTERN.matcher(trimmed).find()) {
                return GroundingCheck.rejected("LLM contradicted actual status (claimed CANCELLED)");
            }
            if (actual != OrderStatus.PICKED_UP && actual != OrderStatus.DELIVERED
                    && PICKED_UP_CLAIM_PATTERN.matcher(trimmed).find()) {
                return GroundingCheck.rejected("LLM contradicted actual status (claimed PICKED_UP)");
            }
            if (order.assignedRiderId() == null && RIDER_ASSIGNED_CLAIM_PATTERN.matcher(trimmed).find()) {
                return GroundingCheck.rejected("LLM fabricated rider assignment");
            }
        }

        boolean etaAvailable = ctx.eta() != null && ctx.eta().available() && ctx.eta().minutes() != null;
        if (!etaAvailable && ETA_MINUTES_PATTERN.matcher(trimmed).find()) {
            // Do not allow fabricated ETA durations when ETA tool returned unavailable
            return GroundingCheck.rejected("LLM invented an arrival duration while ETA is unavailable");
        }

        boolean riderOnline = ctx.riderLocation() != null && ctx.riderLocation().online();
        if (ctx.riderLocation() != null && !riderOnline
                && containsClaim(lower, "currently located at", "live location is", "sharing live coordinates")) {
            return GroundingCheck.rejected("LLM misrepresented stale/offline rider location as live");
        }

        return GroundingCheck.accepted(trimmed);
    }

    private boolean containsClaim(String lower, String... phrases) {
        for (String phrase : phrases) {
            if (lower.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    public record GroundingCheck(boolean valid, String answer, String reason) {
        static GroundingCheck accepted(String answer) {
            return new GroundingCheck(true, answer, null);
        }

        static GroundingCheck rejected(String reason) {
            return new GroundingCheck(false, null, reason);
        }
    }
}
