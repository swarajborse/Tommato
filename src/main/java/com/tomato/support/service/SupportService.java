package com.tomato.support.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.support.dto.SupportAskRequest;
import com.tomato.support.dto.SupportAskResponse;
import com.tomato.support.metrics.SupportMetrics;
import com.tomato.support.security.SupportRateLimiter;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class SupportService {

    private final SupportAgent supportAgent;
    private final SupportRateLimiter rateLimiter;
    private final SupportAiProperties properties;
    private final SupportMetrics metrics;

    public SupportService(
            SupportAgent supportAgent,
            SupportRateLimiter rateLimiter,
            SupportAiProperties properties,
            SupportMetrics metrics
    ) {
        this.supportAgent = supportAgent;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.metrics = metrics;
    }

    public SupportAskResponse ask(SupportAskRequest request, UserPrincipal principal) {
        if (request == null || request.orderId() == null || !StringUtils.hasText(request.question())) {
            throw new BadRequestException("order_id and non-blank question are required");
        }
        String trimmedQuestion = request.question().trim();
        if (trimmedQuestion.length() > properties.maxQuestionLength()) {
            throw new BadRequestException(
                    "Question must not exceed " + properties.maxQuestionLength() + " characters"
            );
        }

        rateLimiter.checkAllowed(principal.getId());
        metrics.recordRequest();

        return supportAgent.handleQuestion(request.orderId(), trimmedQuestion, principal);
    }
}
