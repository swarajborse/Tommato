package com.tomato.support.tool;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.rider.dto.RiderLocationSnapshot;
import com.tomato.rider.service.RiderLocationQueryService;
import com.tomato.support.dto.RiderLocationResult;
import com.tomato.support.metrics.SupportMetrics;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class RiderLocationTool {

    public static final String TOOL_NAME = "rider_location";
    private static final Logger log = LoggerFactory.getLogger(RiderLocationTool.class);

    private final RiderLocationQueryService riderLocationQueryService;
    private final SupportMetrics metrics;

    public RiderLocationTool(RiderLocationQueryService riderLocationQueryService, SupportMetrics metrics) {
        this.riderLocationQueryService = riderLocationQueryService;
        this.metrics = metrics;
    }

    public RiderLocationResult execute(UUID assignedRiderId) {
        metrics.recordToolCall(TOOL_NAME);
        if (assignedRiderId == null) {
            return new RiderLocationResult(false, null, false, null, null, null, false, "No rider assigned yet");
        }
        try {
            Optional<RiderLocationSnapshot> snapshotOpt = riderLocationQueryService.getLatestLocation(assignedRiderId);
            if (snapshotOpt.isEmpty()) {
                return new RiderLocationResult(
                        true, assignedRiderId, false, null, null, null, false,
                        "Rider location is currently unavailable"
                );
            }
            RiderLocationSnapshot snapshot = snapshotOpt.get();
            if (!snapshot.online()) {
                // Never expose stale coordinates as current location
                return new RiderLocationResult(
                        true, assignedRiderId, false, null, null, snapshot.lastSeenAt(), false,
                        "Rider is currently offline or location heartbeat is stale"
                );
            }
            return new RiderLocationResult(
                    true,
                    assignedRiderId,
                    true,
                    snapshot.latitude(),
                    snapshot.longitude(),
                    snapshot.lastSeenAt(),
                    false,
                    null
            );
        } catch (ServiceUnavailableException ex) {
            metrics.recordToolFailure(TOOL_NAME);
            log.warn("Rider location tool degraded for riderId={}: {}", assignedRiderId, ex.getMessage());
            return new RiderLocationResult(
                    true, assignedRiderId, false, null, null, null, true,
                    "Live rider location service is temporarily unavailable"
            );
        }
    }
}
