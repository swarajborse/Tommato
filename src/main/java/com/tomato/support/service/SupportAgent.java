package com.tomato.support.service;

import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.dto.DispatchHistoryResult;
import com.tomato.support.dto.EtaToolResult;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.OrderTimelineResult;
import com.tomato.support.dto.RiderLocationResult;
import com.tomato.support.dto.SupportAskResponse;
import com.tomato.support.dto.SupportToolContext;
import com.tomato.support.enums.SupportIntent;
import com.tomato.support.metrics.SupportMetrics;
import com.tomato.support.tool.DispatchHistoryTool;
import com.tomato.support.tool.EtaTool;
import com.tomato.support.tool.OrderLookupTool;
import com.tomato.support.tool.OrderTimelineTool;
import com.tomato.support.tool.RiderLocationTool;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class SupportAgent {

    private final SupportIntentClassifier intentClassifier;
    private final OrderLookupTool orderLookupTool;
    private final OrderTimelineTool orderTimelineTool;
    private final RiderLocationTool riderLocationTool;
    private final EtaTool etaTool;
    private final DispatchHistoryTool dispatchHistoryTool;
    private final SupportResponseGenerator responseGenerator;
    private final SupportMetrics metrics;

    public SupportAgent(
            SupportIntentClassifier intentClassifier,
            OrderLookupTool orderLookupTool,
            OrderTimelineTool orderTimelineTool,
            RiderLocationTool riderLocationTool,
            EtaTool etaTool,
            DispatchHistoryTool dispatchHistoryTool,
            SupportResponseGenerator responseGenerator,
            SupportMetrics metrics
    ) {
        this.intentClassifier = intentClassifier;
        this.orderLookupTool = orderLookupTool;
        this.orderTimelineTool = orderTimelineTool;
        this.riderLocationTool = riderLocationTool;
        this.etaTool = etaTool;
        this.dispatchHistoryTool = dispatchHistoryTool;
        this.responseGenerator = responseGenerator;
        this.metrics = metrics;
    }

    public SupportAskResponse handleQuestion(UUID authorizedOrderId, String question, UserPrincipal principal) {
        SupportIntentClassifier.ClassificationResult classified = intentClassifier.classify(question);
        SupportIntent intent = classified.intent();
        metrics.recordIntent(intent);

        List<String> sources = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        // Always authorize and ground on actual order lookup first.
        OrderLookupResult orderLookup = orderLookupTool.execute(authorizedOrderId, principal);
        sources.add(OrderLookupTool.TOOL_NAME);

        OrderTimelineResult timeline = null;
        RiderLocationResult riderLocation = null;
        EtaToolResult eta = null;
        DispatchHistoryResult dispatchHistory = null;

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
            }
            case UNKNOWN -> {
                // Only OrderLookup executed for ambiguous questions
            }
        }

        SupportToolContext context = new SupportToolContext(
                intent,
                question.trim(),
                orderLookup,
                timeline,
                riderLocation,
                eta,
                dispatchHistory,
                null,
                List.copyOf(sources),
                List.copyOf(warnings)
        );

        SupportResponseGenerator.GeneratedAnswer generated = responseGenerator.generate(context);
        if (generated.warning() != null && !generated.warning().isBlank()) {
            warnings.add(generated.warning());
        }

        return new SupportAskResponse(
                orderLookup.orderId(),
                generated.answer(),
                intent,
                orderLookup.status(),
                eta != null ? eta.minutes() : null,
                eta != null && eta.available(),
                null,
                generated.responseSource(),
                List.copyOf(sources),
                List.copyOf(warnings)
        );
    }
}
