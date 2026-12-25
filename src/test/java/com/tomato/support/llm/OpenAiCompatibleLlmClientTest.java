package com.tomato.support.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.support.config.SupportAiProperties;
import com.tomato.support.dto.EtaToolResult;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.dto.SupportToolContext;
import com.tomato.support.enums.SupportIntent;
import com.tomato.support.metrics.SupportMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleLlmClientTest {

    @Test
    void shouldHandleSuccessfulResponseProviderErrorTimeoutAndDisabledMode() throws Exception {
        AtomicReference<String> capturedBody = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();

        server.createContext("/ok/v1/chat/completions", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = "{\"choices\":[{\"message\":{\"content\":\"Your order is PICKED_UP and about 8 minutes away (estimate).\"}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.createContext("/err/v1/chat/completions", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.createContext("/slow/v1/chat/completions", exchange -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();

        try {
            ObjectMapper mapper = new ObjectMapper();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            SupportMetrics metrics = new SupportMetrics(registry);
            SupportToolContext ctx = sampleContext();

            // 1. Disabled client skips HTTP call cleanly
            OpenAiCompatibleLlmClient disabled = new OpenAiCompatibleLlmClient(SupportAiProperties.defaults(), mapper, metrics);
            assertThat(disabled.isConfigured()).isFalse();
            assertThat(disabled.generateGroundedResponse(ctx)).isEmpty();

            // 2. HTTP 200 returns grounded model content without leaking secret/PII
            OpenAiCompatibleLlmClient okClient = new OpenAiCompatibleLlmClient(
                    props("http://127.0.0.1:" + port + "/ok/v1", 3000L), mapper, metrics
            );
            Optional<String> okAnswer = okClient.generateGroundedResponse(ctx);
            assertThat(okAnswer).contains("Your order is PICKED_UP and about 8 minutes away (estimate).");
            assertThat(capturedBody.get()).doesNotContain("test-key-not-real");

            // 3. HTTP 500 falls back cleanly and increments llm.errors
            OpenAiCompatibleLlmClient errClient = new OpenAiCompatibleLlmClient(
                    props("http://127.0.0.1:" + port + "/err/v1", 3000L), mapper, metrics
            );
            assertThat(errClient.generateGroundedResponse(ctx)).isEmpty();

            // 4. Timeout falls back cleanly and increments llm.errors
            OpenAiCompatibleLlmClient slowClient = new OpenAiCompatibleLlmClient(
                    props("http://127.0.0.1:" + port + "/slow/v1", 500L), mapper, metrics
            );
            assertThat(slowClient.generateGroundedResponse(ctx)).isEmpty();
            assertThat(registry.counter("tomato.support.llm.errors").count()).isEqualTo(2.0);
        } finally {
            server.stop(0);
        }
    }

    private SupportAiProperties props(String baseUrl, long timeoutMs) {
        return new SupportAiProperties(
                true, "openai-compatible", baseUrl, "test-key-not-real", "gpt-test",
                timeoutMs, 150, 500, 30,
                new SupportAiProperties.DelayThresholds(20, 5, 10, 60)
        );
    }

    private SupportToolContext sampleContext() {
        return new SupportToolContext(
                SupportIntent.ETA_QUERY,
                "When will my order arrive?",
                new OrderLookupResult(UUID.randomUUID(), OrderStatus.PICKED_UP, Instant.now(), Instant.now(),
                        PaymentEligibilityStatus.PAID, UUID.randomUUID(), Instant.now(), 19.87, 75.34, 19.90, 75.35,
                        new BigDecimal("250.00"), "INR"),
                null,
                null,
                new EtaToolResult(true, 8, 2.1, true, Instant.now(), true, null),
                null,
                null,
                List.of("order_lookup", "eta_calculation"),
                List.of()
        );
    }
}
