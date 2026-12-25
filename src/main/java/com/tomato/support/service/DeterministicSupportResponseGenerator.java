package com.tomato.support.service;

import com.tomato.support.dto.DelayAnalysisResponse;
import com.tomato.support.dto.DispatchHistoryResult;
import com.tomato.support.dto.EtaToolResult;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.RiderLocationResult;
import com.tomato.support.dto.SupportToolContext;
import org.springframework.stereotype.Component;

@Component
public class DeterministicSupportResponseGenerator implements SupportResponseGenerator {

    public static final String SOURCE_DETERMINISTIC = "DETERMINISTIC_FALLBACK";

    @Override
    public GeneratedAnswer generate(SupportToolContext ctx) {
        String text = buildAnswer(ctx);
        return new GeneratedAnswer(text, SOURCE_DETERMINISTIC, true, null);
    }

    public String buildAnswer(SupportToolContext ctx) {
        OrderLookupResult order = ctx.orderLookup();
        if (order == null) {
            return "Order details are currently unavailable, so I cannot confirm your order status right now.";
        }

        return switch (ctx.intent()) {
            case ORDER_STATUS -> buildStatusAnswer(order, ctx.dispatchHistory());
            case ORDER_LOCATION -> buildLocationAnswer(order, ctx.riderLocation(), ctx.eta());
            case ETA_QUERY -> buildEtaAnswer(order, ctx.eta());
            case DELAY_REASON -> buildDelayAnswer(order, ctx.delayAnalysis(), ctx.eta());
            case UNKNOWN -> buildStatusAnswer(order, ctx.dispatchHistory())
                    + " You can ask where your order is, when it will arrive, or why it may be delayed.";
        };
    }

    private String buildStatusAnswer(OrderLookupResult order, DispatchHistoryResult dispatch) {
        String base = switch (order.status()) {
            case PLACED -> "Your order is currently PLACED and waiting for restaurant acceptance.";
            case ACCEPTED -> "Your order is ACCEPTED and the restaurant is preparing it.";
            case READY -> order.assignedRiderId() != null
                    ? "Your order is READY and a rider has been assigned for pickup."
                    : "Your order is READY and waiting for a rider to be assigned.";
            case PICKED_UP -> "Your order has been PICKED_UP by the rider and is on its way.";
            case DELIVERED -> "Your order has been DELIVERED.";
            case CANCELLED -> "Your order has been CANCELLED.";
        };
        if (dispatch != null && order.assignedRiderId() == null) {
            if (dispatch.waitingForEligibleRider()) {
                return base + " Dispatch is currently searching for an available rider ("
                        + dispatch.totalAttempts() + " attempt(s) recorded).";
            }
            if (dispatch.offersExpired() > 0 || dispatch.offersRejected() > 0) {
                return base + " No rider has accepted yet ("
                        + dispatch.offersExpired() + " expired, " + dispatch.offersRejected() + " rejected).";
            }
        }
        return base;
    }

    private String buildLocationAnswer(
            OrderLookupResult order,
            RiderLocationResult location,
            EtaToolResult eta
    ) {
        if (order.status() == com.tomato.order.enums.OrderStatus.DELIVERED) {
            return "Your order has already been DELIVERED.";
        }
        if (order.status() == com.tomato.order.enums.OrderStatus.CANCELLED) {
            return "Your order has been CANCELLED, so live tracking is not active.";
        }
        if (order.assignedRiderId() == null) {
            return "Your order is currently " + order.status()
                    + ". No rider has been assigned yet, so live rider location and ETA are currently unavailable.";
        }
        if (location == null || !location.online()) {
            return "Your order is currently " + order.status()
                    + " with an assigned rider, but live rider location is currently unavailable or stale.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Your order is currently ").append(order.status())
                .append(". The assigned rider is online and sharing a live location.");
        if (eta != null && eta.available() && eta.minutes() != null) {
            sb.append(" Estimated arrival is about ").append(eta.minutes()).append(" minute(s) (estimate).");
        } else {
            sb.append(" An arrival estimate is currently unavailable.");
        }
        return sb.toString();
    }

    private String buildEtaAnswer(OrderLookupResult order, EtaToolResult eta) {
        if (order.status() == com.tomato.order.enums.OrderStatus.DELIVERED) {
            return "Your order has already been DELIVERED.";
        }
        if (order.status() == com.tomato.order.enums.OrderStatus.CANCELLED) {
            return "Your order has been CANCELLED, so there is no arrival estimate.";
        }
        if (eta == null || !eta.available() || eta.minutes() == null) {
            String reason = eta != null && eta.reason() != null ? " (" + eta.reason() + ")" : "";
            return "Your order is currently " + order.status()
                    + ". An ETA is currently unavailable" + reason + ".";
        }
        return "Your order is currently " + order.status()
                + ". The estimated arrival time is approximately " + eta.minutes() + " minute(s) (estimate).";
    }

    private String buildDelayAnswer(
            OrderLookupResult order,
            DelayAnalysisResponse delay,
            EtaToolResult eta
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("Your order is currently ").append(order.status()).append(". ");
        if (delay == null) {
            sb.append("The exact reason for any delay cannot currently be confirmed.");
        } else {
            switch (delay.classification()) {
                case RESTAURANT_PREPARATION_DELAY ->
                        sb.append("Possible delay reason: restaurant preparation is taking longer than expected.");
                case DISPATCH_DELAY ->
                        sb.append("Possible delay reason: dispatch assignment is taking longer than usual.");
                case RIDER_UNAVAILABLE ->
                        sb.append("Possible delay reason: no eligible online rider was available during dispatch.");
                case RIDER_ACCEPTANCE_DELAY ->
                        sb.append("Possible delay reason: one or more rider offers expired or were declined before assignment.");
                case RIDER_LOCATION_STALE ->
                        sb.append("Possible delay reason: live location updates from the assigned rider are currently stale or offline.");
                case DELIVERY_TRAVEL_DELAY ->
                        sb.append("Possible delay reason: delivery transit time has exceeded the expected travel window.");
                case UNKNOWN ->
                        sb.append("The exact reason for any delay cannot currently be confirmed from the available records.");
            }
            if (delay.classification() != com.tomato.support.enums.DelayClassification.UNKNOWN) {
                sb.append(" (This is a possible cause based on recorded status evidence, not a confirmed root cause.)");
            }
        }
        if (eta != null && eta.available() && eta.minutes() != null) {
            sb.append(" Estimated arrival is about ").append(eta.minutes()).append(" minute(s).");
        } else if (order.status() != com.tomato.order.enums.OrderStatus.DELIVERED
                && order.status() != com.tomato.order.enums.OrderStatus.CANCELLED) {
            sb.append(" An updated ETA is currently unavailable.");
        }
        return sb.toString();
    }
}
