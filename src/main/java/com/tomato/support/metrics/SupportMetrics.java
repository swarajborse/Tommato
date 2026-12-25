package com.tomato.support.metrics;

import com.tomato.support.enums.DelayClassification;
import com.tomato.support.enums.SupportIntent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class SupportMetrics {

    private final MeterRegistry meterRegistry;
    private final Counter requests;
    private final Timer llmLatency;
    private final Counter llmErrors;
    private final Counter fallbackCount;
    private final Counter delayUnknown;
    private final Counter promptInjectionsFlagged;

    public SupportMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.requests = meterRegistry.counter("tomato.support.requests");
        this.llmLatency = meterRegistry.timer("tomato.support.llm.latency");
        this.llmErrors = meterRegistry.counter("tomato.support.llm.errors");
        this.fallbackCount = meterRegistry.counter("tomato.support.fallback.count");
        this.delayUnknown = meterRegistry.counter("tomato.support.delay.unknown");
        this.promptInjectionsFlagged = meterRegistry.counter("tomato.support.security.injections_flagged");
    }

    public void recordRequest() {
        requests.increment();
    }

    public void recordIntent(SupportIntent intent) {
        meterRegistry.counter("tomato.support.intent", "intent", intent.name()).increment();
    }

    public void recordToolCall(String toolName) {
        meterRegistry.counter("tomato.support.tool.calls", "tool", toolName).increment();
    }

    public void recordToolFailure(String toolName) {
        meterRegistry.counter("tomato.support.tool.failures", "tool", toolName).increment();
    }

    public void recordLlmLatency(Duration duration) {
        llmLatency.record(duration);
    }

    public void recordLlmError() {
        llmErrors.increment();
    }

    public void recordFallback() {
        fallbackCount.increment();
    }

    public void recordDelayClassification(DelayClassification classification) {
        meterRegistry.counter("tomato.support.delay.classifications", "classification", classification.name())
                .increment();
        if (classification == DelayClassification.UNKNOWN) {
            delayUnknown.increment();
        }
    }

    public void recordPromptInjectionFlagged() {
        promptInjectionsFlagged.increment();
    }
}
