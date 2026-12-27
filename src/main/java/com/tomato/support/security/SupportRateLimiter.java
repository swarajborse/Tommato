package com.tomato.support.security;

import com.tomato.common.exception.TooManyRequestsException;
import com.tomato.support.config.SupportAiProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class SupportRateLimiter {

    private static final int MAX_TRACKED_USERS = 10000;
    private static final long WINDOW_SECONDS = 60L;

    private final ConcurrentHashMap<UUID, Deque<Instant>> requestWindows = new ConcurrentHashMap<>();
    private final SupportAiProperties properties;
    private final Clock clock;

    public SupportRateLimiter(SupportAiProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public void checkAllowed(UUID userId) {
        if (userId == null) {
            return;
        }
        int maxPerMinute = properties.rateLimitPerMinute();
        Instant now = Instant.now(clock);
        Instant cutoff = now.minusSeconds(WINDOW_SECONDS);

        if (requestWindows.size() > MAX_TRACKED_USERS) {
            requestWindows.entrySet().removeIf(entry -> {
                Deque<Instant> window = entry.getValue();
                synchronized (window) {
                    while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) {
                        window.pollFirst();
                    }
                    return window.isEmpty();
                }
            });
        }
        Deque<Instant> timestamps = requestWindows.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxPerMinute) {
                Instant oldest = timestamps.peekFirst();
                long retryAfterSeconds = 1L;
                if (oldest != null) {
                    long remaining = oldest.plusSeconds(WINDOW_SECONDS).getEpochSecond() - now.getEpochSecond();
                    retryAfterSeconds = Math.max(1L, remaining);
                }
                throw new TooManyRequestsException(
                        "Support request rate limit exceeded. Please try again shortly.",
                        retryAfterSeconds,
                        maxPerMinute,
                        0L
                );
            }
            timestamps.addLast(now);
        }
    }
}
