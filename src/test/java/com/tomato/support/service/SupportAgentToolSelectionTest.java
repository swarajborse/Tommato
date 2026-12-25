package com.tomato.support.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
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
import com.tomato.support.enums.DelayClassification;
import com.tomato.support.enums.DelayConfidence;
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
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class SupportAgentToolSelectionTest {

    private final OrderLookupTool orderLookupTool = mock(OrderLookupTool.class);
    private final OrderTimelineTool orderTimelineTool = mock(OrderTimelineTool.class);
    private final RiderLocationTool riderLocationTool = mock(RiderLocationTool.class);
    private final EtaTool etaTool = mock(EtaTool.class);
    private final DispatchHistoryTool dispatchHistoryTool = mock(DispatchHistoryTool.class);
    private final DelayAnalysisService delayAnalysisService = mock(DelayAnalysisService.class);
    private final LlmResponseGenerator llmResponseGenerator = mock(LlmResponseGenerator.class);
    private final SupportMetrics metrics = new SupportMetrics(new SimpleMeterRegistry());
    private final SupportAgent agent = new SupportAgent(
            new SupportIntentClassifier(),
            new SupportPromptSanitizer(metrics),
            orderLookupTool,
            orderTimelineTool,
            riderLocationTool,
            etaTool,
            dispatchHistoryTool,
            delayAnalysisService,
            llmResponseGenerator,
            new SupportGroundingGuard(),
            new DeterministicSupportResponseGenerator(),
            SupportAiProperties.defaults(),
            metrics
    );

    @Test
    void shouldSelectOnlyRequiredToolsPerIntentAndIgnoreOrderIdInQuestionText() {
        UUID authorizedOrderId = UUID.randomUUID();
        UUID forgedOrderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        User cust = new User("Cust", "c@test.com", "h", Role.CUSTOMER, "9876543210");
        ReflectionTestUtils.setField(cust, "id", UUID.randomUUID());
        UserPrincipal principal = UserPrincipal.from(cust);

        OrderLookupResult lookup = new OrderLookupResult(
                authorizedOrderId, OrderStatus.PICKED_UP, Instant.now().minusSeconds(600),
                Instant.now().minusSeconds(60), PaymentEligibilityStatus.PAID,
                riderId, Instant.now().minusSeconds(300),
                19.87, 75.34, 19.90, 75.35, new BigDecimal("250.00"), "INR"
        );
        when(orderLookupTool.execute(authorizedOrderId, principal)).thenReturn(lookup);
        when(riderLocationTool.execute(riderId)).thenReturn(
                new RiderLocationResult(true, riderId, true, 19.88, 75.34, Instant.now(), false, null)
        );
        when(etaTool.execute(eq(lookup), any())).thenReturn(
                new EtaToolResult(true, 10, 2.5, true, Instant.now(), true, null)
        );

        // Status query should call ONLY OrderLookup
        SupportAskResponse statusRes = agent.handleQuestion(
                authorizedOrderId, "What is the status of order " + forgedOrderId + "?", principal
        );
        assertThat(statusRes.orderId()).isEqualTo(authorizedOrderId);
        assertThat(statusRes.intent()).isEqualTo(SupportIntent.ORDER_STATUS);
        assertThat(statusRes.sources()).containsExactly("order_lookup");
        verify(orderLookupTool, never()).execute(eq(forgedOrderId), any());
        verify(orderTimelineTool, never()).execute(any(), any(), any(), any());
        verify(dispatchHistoryTool, never()).execute(any());

        // Location query calls OrderLookup + RiderLocation + ETA (not Timeline or Dispatch)
        SupportAskResponse locRes = agent.handleQuestion(authorizedOrderId, "Where is my order?", principal);
        assertThat(locRes.sources()).containsExactly("order_lookup", "rider_location", "eta_calculation");
        assertThat(locRes.etaMinutes()).isEqualTo(10);
        verify(orderTimelineTool, never()).execute(any(), any(), any(), any());

        // Delay query calls all 5 tools
        when(orderTimelineTool.execute(eq(authorizedOrderId), any(), any(), eq(principal))).thenReturn(
                new OrderTimelineResult(authorizedOrderId, lookup.createdAt(), List.of(), OrderStatus.PICKED_UP, 60L)
        );
        when(dispatchHistoryTool.execute(authorizedOrderId)).thenReturn(
                new DispatchHistoryResult(true, null, 1, 1, 0, 0, 0, 1, true, riderId, false, null, null, null)
        );
        when(delayAnalysisService.analyze(any(), any(), any(), any())).thenReturn(
                new DelayAnalysisResponse(authorizedOrderId, DelayClassification.UNKNOWN, DelayConfidence.UNKNOWN,
                        List.of(), List.of("Within thresholds"), Instant.now())
        );
        SupportAskResponse delayRes = agent.handleQuestion(authorizedOrderId, "Why is my order late?", principal);
        assertThat(delayRes.sources()).containsExactly(
                "order_lookup", "order_timeline", "dispatch_history", "rider_location", "eta_calculation", "delay_analysis"
        );
    }
}
