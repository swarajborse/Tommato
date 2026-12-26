package com.tomato.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.tracking.config.TrackingProperties;
import com.tomato.tracking.metrics.TrackingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InMemoryTrackingRouterTest {

    @Test
    void shouldEnforceBoundedConnectionsCleanupStaleSessionsAndIsolateOrders() {
        TrackingProperties props = new TrackingProperties(
                new TrackingProperties.SseProperties(60000L, 15000L, 2, 3),
                new TrackingProperties.EtaProperties(25.0, 3, 5.0),
                true
        );
        TrackingMetrics metrics = new TrackingMetrics(new SimpleMeterRegistry());
        InMemoryTrackingRouter router = new InMemoryTrackingRouter(props, metrics);

        UUID orderA = UUID.randomUUID();
        UUID orderB = UUID.randomUUID();

        var s1 = router.openSubscription(orderA, 0L, 60000L);
        var s2 = router.openSubscription(orderA, 0L, 60000L);
        assertThat(router.getOrderSubscriberCount(orderA)).isEqualTo(2);
        assertThat(metrics.getActiveConnectionsCount()).isEqualTo(2);

        // Per-order cap (2) enforced
        assertThatThrownBy(() -> router.openSubscription(orderA, 0L, 60000L))
                .isInstanceOf(ServiceUnavailableException.class);

        // 3rd global subscription allowed on orderB
        var s3 = router.openSubscription(orderB, 0L, 60000L);
        assertThat(metrics.getActiveConnectionsCount()).isEqualTo(3);

        // Global cap (3) enforced
        assertThatThrownBy(() -> router.openSubscription(UUID.randomUUID(), 0L, 60000L))
                .isInstanceOf(ServiceUnavailableException.class);

        // Closing s1 decrements active connections without affecting s2 or s3
        router.completeSession(s1);
        assertThat(router.getOrderSubscriberCount(orderA)).isEqualTo(1);
        assertThat(router.getOrderSubscriberCount(orderB)).isEqualTo(1);
        assertThat(metrics.getActiveConnectionsCount()).isEqualTo(2);

        // Stale sequence guard on session with lastClientSeq = 5 skips <= 5 and delivers > 5
        var s4 = router.openSubscription(orderB, 5L, 60000L);
        assertThat(router.deliverToSession(s4, "order_status", orderB + ":4", 4L, Map.of("x", 1))).isFalse();
        assertThat(router.deliverToSession(s4, "order_status", orderB + ":6", 6L, Map.of("x", 2))).isTrue();

        router.shutdown();
        assertThat(router.hasAnySubscribers()).isFalse();
        assertThat(metrics.getActiveConnectionsCount()).isZero();
    }

    @Test
    void shouldEvictSequenceEntryOnTerminalBroadcast() {
        TrackingProperties props = new TrackingProperties(
                new TrackingProperties.SseProperties(60000L, 15000L, 2, 3),
                new TrackingProperties.EtaProperties(25.0, 3, 5.0),
                true
        );
        InMemoryTrackingRouter router = new InMemoryTrackingRouter(props, new TrackingMetrics(new SimpleMeterRegistry()));
        UUID orderId = UUID.randomUUID();
        router.openSubscription(orderId, 0L, 60000L);
        long seq1 = router.nextSequence(orderId, 0L);
        long seq2 = router.nextSequence(orderId, seq1);
        assertThat(router.getTrackedSequenceCount()).isEqualTo(1);

        router.broadcastToOrderWithTerminalCompletion(
                orderId, "order_status", orderId + ":" + seq1, seq1, Map.of("status", "DELIVERED"),
                "order_delivered", orderId + ":" + seq2, seq2, Map.of("status", "DELIVERED")
        );

        assertThat(router.getTrackedSequenceCount()).isZero();
        assertThat(router.getOrderSubscriberCount(orderId)).isZero();
    }
}
