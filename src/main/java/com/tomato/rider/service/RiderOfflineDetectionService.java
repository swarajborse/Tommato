package com.tomato.rider.service;

import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderOfflineDetectionService {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineDetectionService.class);

    private final RiderLocationStore locationStore;
    private final RiderRepository riderRepository;
    private final RiderLocationProperties properties;
    private final Clock clock;

    public RiderOfflineDetectionService(
            RiderLocationStore locationStore,
            RiderRepository riderRepository,
            RiderLocationProperties properties,
            Clock clock
    ) {
        this.locationStore = locationStore;
        this.riderRepository = riderRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public List<UUID> detectAndMarkOfflineRiders() {
        Instant now = Instant.now(clock);
        Instant cutoffInclusive = now.minusSeconds(properties.offlineThresholdSeconds());

        List<UUID> expiredRiderIds = locationStore.sweepExpiredRiders(cutoffInclusive);
        if (expiredRiderIds.isEmpty()) {
            return List.of();
        }

        int updatedRows = riderRepository.markRidersOfflineBatch(expiredRiderIds, now);
        log.info(
                "Offline detection sweep evicted {} expired riders from Redis and transitioned {} PG rows to OFFLINE",
                expiredRiderIds.size(),
                updatedRows
        );
        return expiredRiderIds;
    }
}
