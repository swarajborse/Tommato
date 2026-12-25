package com.tomato.support.delay;

import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.order.enums.OrderStatus;
import com.tomato.security.authentication.UserPrincipal;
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
import com.tomato.tracking.service.EtaCalculationService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class DelayAnalysisService {

    private final OrderLookupTool orderLookupTool;
    private final OrderTimelineTool orderTimelineTool;
    private final DispatchHistoryTool dispatchHistoryTool;
    private final RiderLocationTool riderLocationTool;
    private final EtaCalculationService etaCalculationService;
    private final SupportAiProperties aiProperties;
    private final TrackingProperties trackingProperties;
    private final SupportMetrics metrics;
    private final Clock clock;

    public DelayAnalysisService(
            OrderLookupTool orderLookupTool,
            OrderTimelineTool orderTimelineTool,
            DispatchHistoryTool dispatchHistoryTool,
            RiderLocationTool riderLocationTool,
            EtaCalculationService etaCalculationService,
            SupportAiProperties aiProperties,
            TrackingProperties trackingProperties,
            SupportMetrics metrics,
            Clock clock
    ) {
        this.orderLookupTool = orderLookupTool;
        this.orderTimelineTool = orderTimelineTool;
        this.dispatchHistoryTool = dispatchHistoryTool;
        this.riderLocationTool = riderLocationTool;
        this.etaCalculationService = etaCalculationService;
        this.aiProperties = aiProperties;
        this.trackingProperties = trackingProperties;
        this.metrics = metrics;
        this.clock = clock;
    }

    public DelayAnalysisResponse analyzeOrderForAdmin(UUID orderId, UserPrincipal adminPrincipal) {
        OrderLookupResult order = orderLookupTool.execute(orderId, adminPrincipal);
        OrderTimelineResult timeline = orderTimelineTool.execute(
                orderId, order.createdAt(), order.status(), adminPrincipal
        );
        DispatchHistoryResult dispatch = dispatchHistoryTool.execute(orderId);
        RiderLocationResult location = riderLocationTool.execute(order.assignedRiderId());
        return analyze(order, timeline, location, dispatch);
    }

    public DelayAnalysisResponse analyze(
            OrderLookupResult order,
            OrderTimelineResult timeline,
            RiderLocationResult location,
            DispatchHistoryResult dispatch
    ) {
        Instant now = Instant.now(clock);
        if (order == null) {
            return record(new DelayAnalysisResponse(
                    null, DelayClassification.UNKNOWN, DelayConfidence.UNKNOWN,
                    List.of(), List.of("Order lookup evidence was unavailable."), now
            ));
        }

        SupportAiProperties.DelayThresholds thresholds = aiProperties.delayThresholds();
        long prepThresholdSec = thresholds.restaurantPreparationMinutes() * 60L;
        long dispatchThresholdSec = thresholds.dispatchWaitMinutes() * 60L;
        long bufferSec = thresholds.deliveryTravelBufferMinutes() * 60L;
        long staleThresholdSec = thresholds.riderStaleSeconds();

        OrderStatus status = order.status();
        long currentStageSeconds = timeline != null ? timeline.secondsInCurrentStatus() : 0L;
        List<String> evidence = new ArrayList<>();
        List<String> limitations = new ArrayList<>();

        // 1. Rider location stale/offline check on active assigned order (skip when Redis itself is down)
        if (order.assignedRiderId() != null
                && (status == OrderStatus.READY || status == OrderStatus.PICKED_UP)
                && location != null) {
            if (location.redisUnavailable()) {
                limitations.add("Live rider location store (Redis) was unavailable; cannot assess heartbeat freshness.");
            } else if (!location.online()) {
                evidence.add("Order is in " + status + " status with an assigned rider.");
                if (location.lastSeenAt() != null) {
                    long ageSec = Math.max(0L, java.time.Duration.between(location.lastSeenAt(), now).toSeconds());
                    evidence.add("Latest rider heartbeat was received " + ageSec + "s ago (threshold: " + staleThresholdSec + "s).");
                } else {
                    evidence.add("No recent rider location heartbeat is available in Redis.");
                }
                limitations.add("Stale heartbeats indicate lost telemetry, not proof of why the rider stopped reporting.");
                return record(new DelayAnalysisResponse(
                        order.orderId(), DelayClassification.RIDER_LOCATION_STALE,
                        location.lastSeenAt() != null ? DelayConfidence.HIGH : DelayConfidence.MEDIUM,
                        evidence, limitations, now
                ));
            }
        }

        // 2. Dispatch phase delays when order is READY and unassigned
        if (status == OrderStatus.READY && order.assignedRiderId() == null) {
            if (dispatch != null && dispatch.workflowExists()) {
                boolean noRiderReason = dispatch.lastFailureReason() != null
                        && dispatch.lastFailureReason().toLowerCase(Locale.ROOT).contains("no eligible");
                if (dispatch.workflowStatus() == DispatchWorkflowStatus.EXHAUSTED && noRiderReason) {
                    evidence.add("Order entered READY status with no rider assigned.");
                    evidence.add("Dispatch workflow status is EXHAUSTED (" + dispatch.lastFailureReason() + ").");
                    limitations.add("Records reflect rider supply/eligibility at dispatch time, not citywide traffic conditions.");
                    return record(new DelayAnalysisResponse(
                            order.orderId(), DelayClassification.RIDER_UNAVAILABLE,
                            dispatch.offersCreated() == 0 ? DelayConfidence.HIGH : DelayConfidence.MEDIUM,
                            evidence, limitations, now
                    ));
                }

                int declinedOrExpired = dispatch.offersExpired() + dispatch.offersRejected();
                if (declinedOrExpired > 0) {
                    evidence.add("Order is READY and currently has no assigned rider.");
                    if (dispatch.offersExpired() > 0) {
                        evidence.add(dispatch.offersExpired() + " dispatch offer(s) expired without acceptance.");
                    }
                    if (dispatch.offersRejected() > 0) {
                        evidence.add(dispatch.offersRejected() + " dispatch offer(s) were rejected by riders.");
                    }
                    limitations.add("The available records cannot establish why riders declined or missed the offer(s).");
                    DelayConfidence confidence = declinedOrExpired >= 2 ? DelayConfidence.HIGH : DelayConfidence.MEDIUM;
                    return record(new DelayAnalysisResponse(
                            order.orderId(), DelayClassification.RIDER_ACCEPTANCE_DELAY,
                            confidence, evidence, limitations, now
                    ));
                }
            }

            if (timeline != null && currentStageSeconds >= dispatchThresholdSec) {
                evidence.add("Order has remained READY without rider assignment for "
                        + (currentStageSeconds / 60L) + " minute(s) (threshold: "
                        + thresholds.dispatchWaitMinutes() + " minute(s)).");
                if (dispatch != null && dispatch.workflowExists()) {
                    evidence.add("Dispatch workflow is " + dispatch.workflowStatus()
                            + " with " + dispatch.totalAttempts() + " attempt(s).");
                }
                limitations.add("Exact cause cannot be confirmed without rider availability logs.");
                DelayConfidence confidence = currentStageSeconds >= dispatchThresholdSec * 2
                        ? DelayConfidence.HIGH : DelayConfidence.MEDIUM;
                return record(new DelayAnalysisResponse(
                        order.orderId(), DelayClassification.DISPATCH_DELAY,
                        confidence, evidence, limitations, now
                ));
            }
        }

        // 3. Restaurant preparation delay while ACCEPTED
        if (status == OrderStatus.ACCEPTED && timeline != null && currentStageSeconds >= prepThresholdSec) {
            evidence.add("Order has remained in ACCEPTED status for "
                    + (currentStageSeconds / 60L) + " minute(s) (threshold: "
                    + thresholds.restaurantPreparationMinutes() + " minute(s)).");
            evidence.add("No READY transition has been recorded yet.");
            limitations.add("Records cannot distinguish kitchen backlog from unlogged preparation completion.");
            DelayConfidence confidence = currentStageSeconds >= prepThresholdSec * 2
                    ? DelayConfidence.HIGH : DelayConfidence.MEDIUM;
            return record(new DelayAnalysisResponse(
                    order.orderId(), DelayClassification.RESTAURANT_PREPARATION_DELAY,
                    confidence, evidence, limitations, now
            ));
        }

        // 4. Delivery travel delay while PICKED_UP
        if (status == OrderStatus.PICKED_UP && timeline != null) {
            if (hasValidCoords(order.restaurantLatitude(), order.restaurantLongitude())
                    && hasValidCoords(order.deliveryLatitude(), order.deliveryLongitude())) {
                double distanceKm = etaCalculationService.calculateDistanceKm(
                        order.restaurantLatitude(), order.restaurantLongitude(),
                        order.deliveryLatitude(), order.deliveryLongitude()
                );
                double speed = Math.max(
                        trackingProperties.eta().averageSpeedKmh(),
                        trackingProperties.eta().minimumSpeedKmh()
                );
                long expectedTravelSec = Math.round((distanceKm / speed) * 3600.0);
                long thresholdSec = expectedTravelSec + bufferSec;
                if (currentStageSeconds >= thresholdSec) {
                    evidence.add("Order has been in PICKED_UP status for "
                            + (currentStageSeconds / 60L) + " minute(s).");
                    evidence.add(String.format(Locale.ROOT,
                            "Estimated route threshold is %d minute(s) for %.2f km at %.0f km/h plus %d min buffer.",
                            thresholdSec / 60L, distanceKm, speed, thresholds.deliveryTravelBufferMinutes()));
                    limitations.add("Haversine distance does not account for traffic, road closures, or weather.");
                    DelayConfidence confidence = currentStageSeconds >= thresholdSec + bufferSec
                            ? DelayConfidence.HIGH : DelayConfidence.MEDIUM;
                    return record(new DelayAnalysisResponse(
                            order.orderId(), DelayClassification.DELIVERY_TRAVEL_DELAY,
                            confidence, evidence, limitations, now
                    ));
                }
            } else {
                limitations.add("Restaurant or delivery coordinates were missing; travel threshold could not be evaluated.");
            }
        }

        // 5. Fallback UNKNOWN when evidence is missing, terminal, or progressing within thresholds
        if (status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED) {
            limitations.add("Order is in terminal status " + status + "; active delay analysis is not applicable.");
        } else {
            limitations.add("No delay threshold breach was confirmed from the available timeline, dispatch, and location records.");
        }
        return record(new DelayAnalysisResponse(
                order.orderId(), DelayClassification.UNKNOWN, DelayConfidence.UNKNOWN,
                evidence, limitations, now
        ));
    }

    private DelayAnalysisResponse record(DelayAnalysisResponse response) {
        metrics.recordDelayClassification(response.classification());
        return response;
    }

    private boolean hasValidCoords(Double lat, Double lng) {
        return lat != null && lng != null
                && Double.isFinite(lat) && Double.isFinite(lng)
                && lat >= -90.0 && lat <= 90.0
                && lng >= -180.0 && lng <= 180.0;
    }
}
