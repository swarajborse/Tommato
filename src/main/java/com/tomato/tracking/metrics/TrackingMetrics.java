package com.tomato.tracking.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

@Component
public class TrackingMetrics {

    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private final Counter connectionsOpened;
    private final Counter connectionsClosed;
    private final Counter eventsPublished;
    private final Counter deliveryFailures;
    private final Counter locationEvents;
    private final Counter etaFailures;
    private final Counter authFailures;
    private final Counter subscribersCleaned;

    public TrackingMetrics(MeterRegistry meterRegistry) {
        Gauge.builder("tomato.tracking.sse.connections.active", activeConnections, AtomicInteger::get)
                .description("Currently open SSE order tracking connections on this instance")
                .register(meterRegistry);
        this.connectionsOpened = meterRegistry.counter("tomato.tracking.sse.connections.opened");
        this.connectionsClosed = meterRegistry.counter("tomato.tracking.sse.connections.closed");
        this.eventsPublished = meterRegistry.counter("tomato.tracking.events.published");
        this.deliveryFailures = meterRegistry.counter("tomato.tracking.delivery.failures");
        this.locationEvents = meterRegistry.counter("tomato.tracking.location.events");
        this.etaFailures = meterRegistry.counter("tomato.tracking.eta.failures");
        this.authFailures = meterRegistry.counter("tomato.tracking.auth.failures");
        this.subscribersCleaned = meterRegistry.counter("tomato.tracking.subscribers.cleaned");
    }

    public int incrementActiveConnections() {
        connectionsOpened.increment();
        return activeConnections.incrementAndGet();
    }

    public int decrementActiveConnections() {
        connectionsClosed.increment();
        return activeConnections.updateAndGet(current -> Math.max(0, current - 1));
    }

    public int getActiveConnectionsCount() {
        return activeConnections.get();
    }

    public void recordEventPublished() {
        eventsPublished.increment();
    }

    public void recordDeliveryFailure() {
        deliveryFailures.increment();
    }

    public void recordLocationEvent() {
        locationEvents.increment();
    }

    public void recordEtaFailure() {
        etaFailures.increment();
    }

    public void recordAuthFailure() {
        authFailures.increment();
    }

    public void recordSubscriberCleaned() {
        subscribersCleaned.increment();
    }
}
