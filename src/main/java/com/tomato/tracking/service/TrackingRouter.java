package com.tomato.tracking.service;

import java.time.Instant;
import java.util.UUID;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Abstraction for SSE subscription lifecycle and order-scoped event routing.
 * Implementations can back single-instance in-memory routing or distributed pub/sub brokers.
 */
public interface TrackingRouter {

    SubscriptionSession openSubscription(UUID orderId, long lastClientSequence, long timeoutMs);

    long nextSequence(UUID orderId, long minimumFloor);

    boolean deliverToSession(SubscriptionSession session, String eventName, String eventId, long sequence, Object payload);

    void broadcastToOrder(UUID orderId, String eventName, String eventId, long sequence, Object payload);

    void broadcastToOrderWithTerminalCompletion(
            UUID orderId,
            String statusEventName,
            String statusEventId,
            long statusSequence,
            Object statusPayload,
            String terminalEventName,
            String terminalEventId,
            long terminalSequence,
            Object terminalPayload
    );

    void completeSession(SubscriptionSession session);

    void completeOrderSubscribers(UUID orderId);

    void sendHeartbeats(Instant now);

    boolean hasAnySubscribers();

    boolean hasSubscribersForOrder(UUID orderId);

    int getOrderSubscriberCount(UUID orderId);

    interface SubscriptionSession {
        UUID sessionId();

        UUID orderId();

        long minimumAcceptedSequence();

        SseEmitter emitter();
    }
}
