package com.tomato.support.service;

import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.support.delay.DelayAnalysisService;
import com.tomato.support.dto.DelayAnalysisResponse;
import com.tomato.support.dto.DispatchHistoryResult;
import com.tomato.support.dto.EtaToolResult;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.OrderTimelineResult;
import com.tomato.support.dto.RiderLocationResult;
import com.tomato.support.dto.SupportAskResponse;
import com.tomato.support.dto.SupportToolContext;
import com.tomato.support.enums.SupportIntent;
import com.tomato.support.llm.LlmResponseGenerator;
import com.tomato.support.metrics.SupportMetrics;
import com.tomato.support.security.SupportGroundingGuard;
import com.tomato.support.security.SupportPromptSanitizer;
import com.tomato.support.tool.DispatchHistoryTool;
import com.tomato.support.tool.EtaTool;
import com.tomato.support.tool.OrderLookupTool;
import com.tomato.support.tool.OrderTimelineTool;
import com.tomato.support.tool.RiderLocationTool;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class SupportAgent {

    public static final String SOURCE_LLM = "LLM";
    private static final Logger log = LoggerFactory.getLogger(SupportAgent.class);

    private final SupportIntentClassifier intentClassifier;
    private final SupportPromptSanitizer promptSanitizer;
    private final OrderLookupTool orderLookupTool;
    private final OrderTimelineTool orderTimelineTool;
    private final RiderLocationTool riderLocationTool;
    private final EtaTool etaTool;
    private final DispatchHistoryTool dispatchHistoryTool;
    private final DelayAnalysisService delayAnalysisService;
    private final LlmResponseGenerator llmResponseGenerator;
    private final SupportGroundingGuard groundingGuard;
    private final SupportResponseGenerator deterministicFallback;
    private final SupportAiProperties aiProperties;
    private final SupportMetrics metrics;

    public SupportAgent(
            SupportIntentClassifier intentClassifier,
            SupportPromptSanitizer promptSanitizer,
            OrderLookupTool orderLookupTool,
            OrderTimelineTool orderTimelineTool,
            RiderLocationTool riderLocationTool,
            EtaTool etaTool,
            DispatchHistoryTool dispatchHistoryTool,
            DelayAnalysisService delayAnalysisService,
            LlmResponseGenerator llmResponseGenerator,
            SupportGroundingGuard groundingGuard,
            SupportResponseGenerator deterministicFallback,
            SupportAiProperties aiProperties,
            SupportMetrics metrics
    ) {
        this.intentClassifier = intentClassifier;
        this.promptSanitizer = promptSanitizer;
        this.orderLookupTool = orderLookupTool;
        this.orderTimelineTool = orderTimelineTool;
        this.riderLocationTool = riderLocationTool;
        this.etaTool = etaTool;
        this.dispatchHistoryTool = dispatchHistoryTool;
        this.delayAnalysisService = delayAnalysisService;
        this.llmResponseGenerator = llmResponseGenerator;
        this.groundingGuard = groundingGuard;
        this.deterministicFallback = deterministicFallback;
        this.aiProperties = aiProperties;
        this.metrics = metrics;
    }

    public SupportAskResponse handleQuestion(UUID authorizedOrderId, String rawQuestion, UserPrincipal principal) {
        SupportPromptSanitizer.SanitizedQuestion sanitized =
                promptSanitizer.sanitize(rawQuestion, aiProperties.maxQuestionLength());
        SupportIntentClassifier.ClassificationResult classified = intentClassifier.classify(sanitized.text());
        SupportIntent intent = classified.intent();
        metrics.recordIntent(intent);

        List<String> sources = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (sanitized.injectionSuspected()) {
            warnings.add("Unsupported instructions in the question were ignored for security.");
        }

        // Always authorize and ground on actual order lookup first (ignoring any order ID mentioned inside question text).
        OrderLookupResult orderLookup = orderLookupTool.execute(authorizedOrderId, principal);
        sources.add(OrderLookupTool.TOOL_NAME);

        OrderTimelineResult timeline = null;
        RiderLocationResult riderLocation = null;
        EtaToolResult eta = null;
        DispatchHistoryResult dispatchHistory = null;
        DelayAnalysisResponse delayAnalysis = null;

        switch (intent) {
            case ORDER_STATUS -> {
                if (classified.includeDispatchHistory()) {
                    dispatchHistory = dispatchHistoryTool.execute(authorizedOrderId);
                    sources.add(DispatchHistoryTool.TOOL_NAME);
                }
            }
            case ORDER_LOCATION -> {
                riderLocation = riderLocationTool.execute(orderLookup.assignedRiderId());
                sources.add(RiderLocationTool.TOOL_NAME);
                if (riderLocation.redisUnavailable()) {
                    warnings.add("Live rider location service is temporarily unavailable.");
                }
                eta = etaTool.execute(orderLookup, riderLocation);
                sources.add(EtaTool.TOOL_NAME);
                if (classified.includeDispatchHistory()) {
                    dispatchHistory = dispatchHistoryTool.execute(authorizedOrderId);
                    sources.add(DispatchHistoryTool.TOOL_NAME);
                }
            }
            case ETA_QUERY -> {
                if (orderLookup.assignedRiderId() != null) {
                    riderLocation = riderLocationTool.execute(orderLookup.assignedRiderId());
                    sources.add(RiderLocationTool.TOOL_NAME);
                    if (riderLocation.redisUnavailable()) {
                        warnings.add("Live rider location service is temporarily unavailable.");
                    }
                }
                eta = etaTool.execute(orderLookup, riderLocation);
                sources.add(EtaTool.TOOL_NAME);
            }
            case DELAY_REASON -> {
                timeline = orderTimelineTool.execute(
                        authorizedOrderId, orderLookup.createdAt(), orderLookup.status(), principal
                );
                sources.add(OrderTimelineTool.TOOL_NAME);
                dispatchHistory = dispatchHistoryTool.execute(authorizedOrderId);
                sources.add(DispatchHistoryTool.TOOL_NAME);
                riderLocation = riderLocationTool.execute(orderLookup.assignedRiderId());
                sources.add(RiderLocationTool.TOOL_NAME);
                if (riderLocation.redisUnavailable()) {
                    warnings.add("Live rider location service is temporarily unavailable.");
                }
                eta = etaTool.execute(orderLookup, riderLocation);
                sources.add(EtaTool.TOOL_NAME);
                delayAnalysis = delayAnalysisService.analyze(orderLookup, timeline, riderLocation, dispatchHistory);
                sources.add("delay_analysis");
            }
            case UNKNOWN -> {
                // Ambiguous requests execute OrderLookup only.
            }
        }

        SupportToolContext context = new SupportToolContext(
                intent,
                sanitized.text(),
                orderLookup,
                timeline,
                riderLocation,
                eta,
                dispatchHistory,
                delayAnalysis,
                List.copyOf(sources),
                List.copyOf(warnings)
        );

        String answer;
        String responseSource;
        if (!sanitized.injectionSuspected() && llmResponseGenerator.isConfigured()) {
            Optional<String> llmCandidate = llmResponseGenerator.generateGroundedResponse(context);
            if (llmCandidate.isPresent()) {
                SupportGroundingGuard.GroundingCheck check = groundingGuard.validate(llmCandidate.get(), context);
                if (check.valid()) {
                    answer = check.answer();
                    responseSource = SOURCE_LLM;
                } else {
                    metrics.recordLlmError();
                    metrics.recordFallback();
                    log.warn("Rejected ungrounded LLM answer for orderId={}: {}", authorizedOrderId, check.reason());
                    answer = deterministicFallback.generate(context).answer();
                    responseSource = DeterministicSupportResponseGenerator.SOURCE_DETERMINISTIC;
                    warnings.add("Returned verified deterministic response because model output failed grounding checks.");
                }
            } else {
                metrics.recordFallback();
                answer = deterministicFallback.generate(context).answer();
                responseSource = DeterministicSupportResponseGenerator.SOURCE_DETERMINISTIC;
                warnings.add("Returned deterministic grounded response because the LLM provider was unavailable.");
            }
        } else {
            metrics.recordFallback();
            answer = deterministicFallback.generate(context).answer();
            responseSource = DeterministicSupportResponseGenerator.SOURCE_DETERMINISTIC;
        }

        return new SupportAskResponse(
                orderLookup.orderId(),
                answer,
                intent,
                orderLookup.status(),
                eta != null ? eta.minutes() : null,
                eta != null && eta.available(),
                delayAnalysis != null ? delayAnalysis.classification() : null,
                responseSource,
                List.copyOf(sources),
                List.copyOf(warnings)
        );
    }
}
