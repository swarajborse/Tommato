package com.tomato.tracking.worker;

import com.tomato.tracking.service.TrackingRouter;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        name = "tomato.tracking.heartbeat-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class SseHeartbeatScheduler {

    private static final Logger log = LoggerFactory.getLogger(SseHeartbeatScheduler.class);

    private final TrackingRouter trackingRouter;
    private final Clock clock;

    public SseHeartbeatScheduler(TrackingRouter trackingRouter, Clock clock) {
        this.trackingRouter = trackingRouter;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${tomato.tracking.sse.heartbeat-interval-ms:15000}")
    public void publishHeartbeats() {
        try {
            if (trackingRouter.hasAnySubscribers()) {
                trackingRouter.sendHeartbeats(Instant.now(clock));
            }
        } catch (RuntimeException ex) {
            log.warn("Error sending SSE tracking heartbeats: {}", ex.getMessage());
        }
    }
}
