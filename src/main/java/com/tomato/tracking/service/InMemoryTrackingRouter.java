package com.tomato.tracking.service;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.dto.HeartbeatTrackingPayload;
import com.tomato.tracking.metrics.TrackingMetrics;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Bounded single-instance in-memory SSE router. Multi-instance deployments require
 * swapping this bean for a shared broker such as Redis Pub/Sub.
 */
@Component
public class InMemoryTrackingRouter implements TrackingRouter {

    private static final Logger log = LoggerFactory.getLogger(InMemoryTrackingRouter.class);
    private static final int MAX_TRACKED_SEQUENCES = 20_000;

    private final ConcurrentHashMap<UUID, CopyOnWriteArraySet<ManagedSession>> orderSubscribers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, AtomicLong> orderSequences = new ConcurrentHashMap<>();
    private final AtomicInteger totalSubscriptions = new AtomicInteger(0);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    private final TrackingProperties trackingProperties;
    private final TrackingMetrics metrics;

    public InMemoryTrackingRouter(TrackingProperties trackingProperties, TrackingMetrics metrics) {
        this.trackingProperties = trackingProperties;
        this.metrics = metrics;
    }

    @Override
    public SubscriptionSession openSubscription(UUID orderId, long lastClientSequence, long timeoutMs) {
        if (shuttingDown.get()) {
            throw new ServiceUnavailableException("Order tracking service is shutting down");
        }

        int maxPerOrder = trackingProperties.sse().maxConnectionsPerOrder();
        int maxTotal = trackingProperties.sse().maxTotalConnections();

        synchronized (this) {
            int currentTotal = totalSubscriptions.get();
            if (currentTotal >= maxTotal) {
                throw new ServiceUnavailableException("Maximum active SSE tracking connections reached");
            }
            CopyOnWriteArraySet<ManagedSession> existing = orderSubscribers.get(orderId);
            if (existing != null && existing.size() >= maxPerOrder) {
                throw new ServiceUnavailableException("Maximum SSE tracking connections reached for this order");
            }

            SseEmitter emitter = new SseEmitter(timeoutMs);
            ManagedSession session = new ManagedSession(UUID.randomUUID(), orderId, lastClientSequence, emitter);
            orderSubscribers.computeIfAbsent(orderId, ignored -> new CopyOnWriteArraySet<>()).add(session);
            totalSubscriptions.incrementAndGet();
            metrics.incrementActiveConnections();

            emitter.onCompletion(() -> removeSession(session, false));
            emitter.onTimeout(() -> {
                removeSession(session, true);
                safeComplete(session);
            });
            emitter.onError(ex -> {
                metrics.recordDeliveryFailure();
                removeSession(session, true);
            });

            log.debug("Opened SSE tracking subscription sessionId={} orderId={}", session.sessionId(), orderId);
            return session;
        }
    }

    @Override
    public long nextSequence(UUID orderId, long minimumFloor) {
        if (orderSequences.size() > MAX_TRACKED_SEQUENCES && !orderSequences.containsKey(orderId)) {
            orderSequences.keySet().removeIf(id -> !hasSubscribersForOrder(id));
        }
        AtomicLong counter = orderSequences.computeIfAbsent(orderId, ignored -> new AtomicLong(0L));
        return counter.updateAndGet(current -> Math.max(current + 1L, minimumFloor + 1L));
    }

    @Override
    public boolean deliverToSession(
            SubscriptionSession handle,
            String eventName,
            String eventId,
            long sequence,
            Object payload
    ) {
        if (!(handle instanceof ManagedSession session)) {
            return false;
        }
        if (sequence > 0 && sequence <= session.minimumAcceptedSequence()) {
            return false;
        }
        if (!session.trySend(eventName, eventId, payload)) {
            metrics.recordDeliveryFailure();
            removeSession(session, true);
            return false;
        }
        metrics.recordEventPublished();
        return true;
    }

    @Override
    public void broadcastToOrder(UUID orderId, String eventName, String eventId, long sequence, Object payload) {
        CopyOnWriteArraySet<ManagedSession> sessions = orderSubscribers.get(orderId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        for (ManagedSession session : sessions) {
            deliverToSession(session, eventName, eventId, sequence, payload);
        }
    }

    @Override
    public void broadcastToOrderWithTerminalCompletion(
            UUID orderId,
            String statusEventName,
            String statusEventId,
            long statusSequence,
            Object statusPayload,
            String terminalEventName,
            String terminalEventId,
            long terminalSequence,
            Object terminalPayload
    ) {
        CopyOnWriteArraySet<ManagedSession> sessions = orderSubscribers.get(orderId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        List<ManagedSession> snapshot = new ArrayList<>(sessions);
        for (ManagedSession session : snapshot) {
            boolean statusOk = deliverToSession(session, statusEventName, statusEventId, statusSequence, statusPayload);
            if (statusOk && terminalEventName != null && terminalPayload != null) {
                deliverToSession(session, terminalEventName, terminalEventId, terminalSequence, terminalPayload);
            }
            completeSession(session);
        }
        orderSequences.remove(orderId);
    }

    @Override
    public void completeSession(SubscriptionSession handle) {
        if (!(handle instanceof ManagedSession session)) {
            return;
        }
        safeComplete(session);
        removeSession(session, false);
    }

    @Override
    public void completeOrderSubscribers(UUID orderId) {
        CopyOnWriteArraySet<ManagedSession> sessions = orderSubscribers.get(orderId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        for (ManagedSession session : new ArrayList<>(sessions)) {
            completeSession(session);
        }
    }

    @Override
    public void sendHeartbeats(Instant now) {
        if (shuttingDown.get() || orderSubscribers.isEmpty()) {
            return;
        }
        HeartbeatTrackingPayload payload = new HeartbeatTrackingPayload(now);
        for (Map.Entry<UUID, CopyOnWriteArraySet<ManagedSession>> entry : orderSubscribers.entrySet()) {
            CopyOnWriteArraySet<ManagedSession> sessions = entry.getValue();
            if (sessions == null || sessions.isEmpty()) {
                continue;
            }
            for (ManagedSession session : sessions) {
                if (!session.trySend("heartbeat", null, payload)) {
                    metrics.recordDeliveryFailure();
                    removeSession(session, true);
                }
            }
        }
    }

    @Override
    public boolean hasAnySubscribers() {
        return totalSubscriptions.get() > 0;
    }

    @Override
    public boolean hasSubscribersForOrder(UUID orderId) {
        CopyOnWriteArraySet<ManagedSession> sessions = orderSubscribers.get(orderId);
        return sessions != null && !sessions.isEmpty();
    }

    @Override
    public int getOrderSubscriberCount(UUID orderId) {
        CopyOnWriteArraySet<ManagedSession> sessions = orderSubscribers.get(orderId);
        return sessions != null ? sessions.size() : 0;
    }

    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        shutdown();
    }

    @PreDestroy
    public void shutdown() {
        if (!shuttingDown.compareAndSet(false, true) && orderSubscribers.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, CopyOnWriteArraySet<ManagedSession>> entry : orderSubscribers.entrySet()) {
            for (ManagedSession session : new ArrayList<>(entry.getValue())) {
                safeComplete(session);
                removeSession(session, true);
            }
        }
        orderSubscribers.clear();
    }

    public int getTrackedSequenceCount() {
        return orderSequences.size();
    }

    public static String formatEventId(UUID orderId, long sequence) {
        return orderId + ":" + sequence;
    }

    private void removeSession(ManagedSession session, boolean cleanedUpAbnormally) {
        if (session.markClosed()) {
            totalSubscriptions.updateAndGet(current -> Math.max(0, current - 1));
            metrics.decrementActiveConnections();
            if (cleanedUpAbnormally) {
                metrics.recordSubscriberCleaned();
            }
        }
        CopyOnWriteArraySet<ManagedSession> set = orderSubscribers.get(session.orderId());
        if (set != null) {
            set.remove(session);
            if (set.isEmpty()) {
                orderSubscribers.remove(session.orderId(), set);
            }
        }
    }

    private void safeComplete(ManagedSession session) {
        if (!session.isClosed()) {
            session.safeComplete();
        }
    }

    private static final class ManagedSession implements SubscriptionSession {
        private final UUID sessionId;
        private final UUID orderId;
        private final long minimumAcceptedSequence;
        private final SseEmitter emitter;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final Object sendLock = new Object();

        private ManagedSession(
                UUID sessionId,
                UUID orderId,
                long minimumAcceptedSequence,
                SseEmitter emitter
        ) {
            this.sessionId = sessionId;
            this.orderId = orderId;
            this.minimumAcceptedSequence = minimumAcceptedSequence;
            this.emitter = emitter;
        }

        @Override
        public UUID sessionId() {
            return sessionId;
        }

        @Override
        public UUID orderId() {
            return orderId;
        }

        @Override
        public long minimumAcceptedSequence() {
            return minimumAcceptedSequence;
        }

        @Override
        public SseEmitter emitter() {
            return emitter;
        }

        private boolean trySend(String eventName, String eventId, Object payload) {
            synchronized (sendLock) {
                if (closed.get()) {
                    return false;
                }
                try {
                    SseEmitter.SseEventBuilder builder = SseEmitter.event()
                            .name(eventName)
                            .data(payload, MediaType.APPLICATION_JSON);
                    if (eventId != null) {
                        builder.id(eventId);
                    }
                    emitter.send(builder);
                    return true;
                } catch (Exception ex) {
                    log.debug("Closing broken SSE session sessionId={} orderId={}: {}",
                            sessionId, orderId, ex.getClass().getSimpleName());
                    return false;
                }
            }
        }

        private void safeComplete() {
            synchronized (sendLock) {
                try {
                    emitter.complete();
                } catch (IllegalStateException ignored) {
                    // Already completed or async context closed
                }
            }
        }

        private boolean markClosed() {
            return closed.compareAndSet(false, true);
        }

        private boolean isClosed() {
            return closed.get();
        }
    }
}
