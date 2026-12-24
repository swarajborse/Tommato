package com.tomato.rider.service;

import com.tomato.common.exception.ServiceUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        name = "tomato.rider.location.offline-monitor-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class RiderOfflineMonitor {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineMonitor.class);

    private final RiderOfflineDetectionService offlineDetectionService;

    public RiderOfflineMonitor(RiderOfflineDetectionService offlineDetectionService) {
        this.offlineDetectionService = offlineDetectionService;
    }

    @Scheduled(fixedDelayString = "${tomato.rider.location.offline-check-interval-ms:10000}")
    public void sweepStaleRiders() {
        try {
            offlineDetectionService.detectAndMarkOfflineRiders();
        } catch (ServiceUnavailableException ex) {
            log.warn("Skipping scheduled offline sweep while Redis is unavailable: {}", ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Unexpected error during scheduled rider offline detection sweep", ex);
        }
    }
}
