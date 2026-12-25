package com.tomato.support.delay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.support.dto.DelayAnalysisResponse;
import com.tomato.support.dto.DispatchHistoryResult;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.OrderTimelineResult;
import com.tomato.support.dto.RiderLocationResult;
import com.tomato.support.enums.DelayClassification;
import com.tomato.support.enums.DelayConfidence;
import com.tomato.support.metrics.SupportMetrics;
import com.tomato.support.tool.DispatchHistoryTool;
import com.tomato.support.tool.OrderLookupTool;
import com.tomato.support.tool.OrderTimelineTool;
import com.tomato.support.tool.RiderLocationTool;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.metrics.TrackingMetrics;
import com.tomato.tracking.service.EtaCalculationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DelayAnalysisServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-25T12:30:00Z");

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final DelayAnalysisService service = new DelayAnalysisService(
            mock(OrderLookupTool.class),
            mock(OrderTimelineTool.class),
            mock(DispatchHistoryTool.class),
            mock(RiderLocationTool.class),
            new EtaCalculationService(TrackingProperties.defaults(), new TrackingMetrics(meterRegistry)),
            SupportAiProperties.defaults(),
            TrackingProperties.defaults(),
            new SupportMetrics(meterRegistry),
            Clock.fixed(NOW, ZoneOffset.UTC)
    );

    @Test
    void shouldClassifyAllSupportedDelayReasonsAndUnknownHonestly() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        // 1. RESTAURANT_PREPARATION_DELAY (ACCEPTED 45m >= 2*20m -> HIGH)
        DelayAnalysisResponse prep = service.analyze(
                order(orderId, OrderStatus.ACCEPTED, null, 19.8762, 75.3433, 19.90, 75.35),
                timeline(orderId, OrderStatus.ACCEPTED, 45 * 60L),
                null,
                null
        );
        assertThat(prep.classification()).isEqualTo(DelayClassification.RESTAURANT_PREPARATION_DELAY);
        assertThat(prep.confidence()).isEqualTo(DelayConfidence.HIGH);

        // 2. RIDER_UNAVAILABLE (READY unassigned EXHAUSTED with 0 offers -> HIGH)
        DelayAnalysisResponse unavail = service.analyze(
                order(orderId, OrderStatus.READY, null, 19.8762, 75.3433, 19.90, 75.35),
                timeline(orderId, OrderStatus.READY, 360L),
                null,
                new DispatchHistoryResult(true, DispatchWorkflowStatus.EXHAUSTED, 0, 0, 0, 0, 0, 0,
                        false, null, true, "No eligible nearby riders available", null, NOW)
        );
        assertThat(unavail.classification()).isEqualTo(DelayClassification.RIDER_UNAVAILABLE);
        assertThat(unavail.confidence()).isEqualTo(DelayConfidence.HIGH);

        // 3. RIDER_ACCEPTANCE_DELAY (READY unassigned, 2 expired offers -> HIGH)
        DelayAnalysisResponse acceptDelay = service.analyze(
                order(orderId, OrderStatus.READY, null, 19.8762, 75.3433, 19.90, 75.35),
                timeline(orderId, OrderStatus.READY, 120L),
                null,
                new DispatchHistoryResult(true, DispatchWorkflowStatus.OFFERING, 2, 2, 0, 2, 0, 0,
                        false, null, true, null, NOW.minusSeconds(120), NOW)
        );
        assertThat(acceptDelay.classification()).isEqualTo(DelayClassification.RIDER_ACCEPTANCE_DELAY);
        assertThat(acceptDelay.confidence()).isEqualTo(DelayConfidence.HIGH);

        // 4. DISPATCH_DELAY (READY unassigned >= 5 min, no expired/rejected)
        DelayAnalysisResponse dispatchDelay = service.analyze(
                order(orderId, OrderStatus.READY, null, 19.8762, 75.3433, 19.90, 75.35),
                timeline(orderId, OrderStatus.READY, 7 * 60L),
                null,
                new DispatchHistoryResult(true, DispatchWorkflowStatus.PENDING, 1, 1, 0, 0, 1, 0,
                        false, null, true, null, NOW.minusSeconds(300), NOW)
        );
        assertThat(dispatchDelay.classification()).isEqualTo(DelayClassification.DISPATCH_DELAY);
        assertThat(dispatchDelay.confidence()).isEqualTo(DelayConfidence.MEDIUM);

        // 5. RIDER_LOCATION_STALE (assigned, offline heartbeat -> HIGH)
        DelayAnalysisResponse stale = service.analyze(
                order(orderId, OrderStatus.PICKED_UP, riderId, 19.8762, 75.3433, 19.90, 75.35),
                timeline(orderId, OrderStatus.PICKED_UP, 300L),
                new RiderLocationResult(true, riderId, false, null, null, NOW.minusSeconds(180), false, "Stale"),
                null
        );
        assertThat(stale.classification()).isEqualTo(DelayClassification.RIDER_LOCATION_STALE);
        assertThat(stale.confidence()).isEqualTo(DelayConfidence.HIGH);

        // 6. DELIVERY_TRAVEL_DELAY (PICKED_UP with online rider, elapsed far above route+buffer)
        DelayAnalysisResponse travel = service.analyze(
                order(orderId, OrderStatus.PICKED_UP, riderId, 19.8762, 75.3433, 19.9000, 75.3433),
                timeline(orderId, OrderStatus.PICKED_UP, 40 * 60L),
                new RiderLocationResult(true, riderId, true, 19.89, 75.3433, NOW.minusSeconds(5), false, null),
                null
        );
        assertThat(travel.classification()).isEqualTo(DelayClassification.DELIVERY_TRAVEL_DELAY);
        assertThat(travel.confidence()).isEqualTo(DelayConfidence.HIGH);

        // 7. UNKNOWN when Redis is unreachable (do not misclassify as rider stale)
        DelayAnalysisResponse redisDown = service.analyze(
                order(orderId, OrderStatus.PICKED_UP, riderId, 19.8762, 75.3433, 19.90, 75.35),
                timeline(orderId, OrderStatus.PICKED_UP, 120L),
                new RiderLocationResult(true, riderId, false, null, null, null, true, "Redis down"),
                null
        );
        assertThat(redisDown.classification()).isEqualTo(DelayClassification.UNKNOWN);
        assertThat(redisDown.confidence()).isEqualTo(DelayConfidence.UNKNOWN);

        // 8. UNKNOWN when coordinates are missing on PICKED_UP order
        DelayAnalysisResponse missingCoords = service.analyze(
                order(orderId, OrderStatus.PICKED_UP, riderId, null, null, null, null),
                timeline(orderId, OrderStatus.PICKED_UP, 60 * 60L),
                new RiderLocationResult(true, riderId, true, 19.89, 75.34, NOW, false, null),
                null
        );
        assertThat(missingCoords.classification()).isEqualTo(DelayClassification.UNKNOWN);
    }

    private OrderLookupResult order(
            UUID id, OrderStatus status, UUID riderId,
            Double rLat, Double rLng, Double dLat, Double dLng
    ) {
        return new OrderLookupResult(
                id, status, NOW.minusSeconds(3600), NOW,
                PaymentEligibilityStatus.PAID, riderId, riderId != null ? NOW.minusSeconds(1200) : null,
                rLat, rLng, dLat, dLng, new BigDecimal("300.00"), "INR"
        );
    }

    private OrderTimelineResult timeline(UUID id, OrderStatus status, long secondsInCurrent) {
        return new OrderTimelineResult(id, NOW.minusSeconds(3600), List.of(), status, secondsInCurrent);
    }
}
