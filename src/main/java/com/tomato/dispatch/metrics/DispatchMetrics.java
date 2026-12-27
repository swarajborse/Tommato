package com.tomato.dispatch.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class DispatchMetrics {

    private final Counter eventsReceived;
    private final Counter dispatchAttempts;
    private final Counter offersCreated;
    private final Counter offersAccepted;
    private final Counter offersRejected;
    private final Counter offersExpired;
    private final Counter workflowsExhausted;
    private final Counter processingFailures;
    private final Counter assignmentConflicts;
    private final Counter batchAccepted;
    private final Counter surgeActivations;
    private final Counter surgeFallbacks;
    private final Timer dispatchLatency;
    private final MeterRegistry meterRegistry;

    public DispatchMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.eventsReceived = meterRegistry.counter("tomato.dispatch.events.received");
        this.dispatchAttempts = meterRegistry.counter("tomato.dispatch.attempts");
        this.offersCreated = meterRegistry.counter("tomato.dispatch.offers.created");
        this.offersAccepted = meterRegistry.counter("tomato.dispatch.offers.accepted");
        this.offersRejected = meterRegistry.counter("tomato.dispatch.offers.rejected");
        this.offersExpired = meterRegistry.counter("tomato.dispatch.offers.expired");
        this.workflowsExhausted = meterRegistry.counter("tomato.dispatch.exhausted");
        this.processingFailures = meterRegistry.counter("tomato.dispatch.failures");
        this.assignmentConflicts = meterRegistry.counter("tomato.dispatch.conflicts");
        this.batchAccepted = meterRegistry.counter("tomato.dispatch.batch.accepted");
        this.surgeActivations = meterRegistry.counter("tomato.dispatch.surge.activations");
        this.surgeFallbacks = meterRegistry.counter("tomato.dispatch.surge.fallbacks");
        this.dispatchLatency = meterRegistry.timer("tomato.dispatch.latency");
    }

    public void recordEventReceived() {
        eventsReceived.increment();
    }

    public void recordDispatchAttempt() {
        dispatchAttempts.increment();
    }

    public void recordOfferCreated() {
        offersCreated.increment();
    }

    public void recordOfferAccepted() {
        offersAccepted.increment();
    }

    public void recordOfferRejected() {
        offersRejected.increment();
    }

    public void recordOfferExpired() {
        offersExpired.increment();
    }

    public void recordWorkflowExhausted() {
        workflowsExhausted.increment();
    }

    public void recordProcessingFailure() {
        processingFailures.increment();
    }

    public void recordAssignmentConflict() {
        assignmentConflicts.increment();
    }

    public void recordBatchAccepted() {
        batchAccepted.increment();
    }

    public void recordBatchRejected(String reason) {
        String safeReason = (reason == null || reason.isBlank()) ? "UNKNOWN" : reason;
        meterRegistry.counter("tomato.dispatch.batch.rejected", "reason", safeReason).increment();
    }

    public void recordSurgeActivation() {
        surgeActivations.increment();
    }

    public void recordSurgeFallback() {
        surgeFallbacks.increment();
    }

    public void recordDispatchLatency(Duration duration) {
        dispatchLatency.record(duration);
    }
}
