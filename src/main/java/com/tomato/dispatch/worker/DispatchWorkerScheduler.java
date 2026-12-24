package com.tomato.dispatch.worker;

import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.dispatch.service.DispatchWorkflowService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        name = "tomato.dispatch.worker-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class DispatchWorkerScheduler {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorkerScheduler.class);
    private static final int BATCH_LIMIT = 20;

    private final DispatchOutboxEventRepository outboxRepository;
    private final DispatchWorkflowRepository workflowRepository;
    private final DispatchWorkflowService workflowService;
    private final DispatchWorkerService dispatchWorkerService;
    private final Clock clock;

    public DispatchWorkerScheduler(
            DispatchOutboxEventRepository outboxRepository,
            DispatchWorkflowRepository workflowRepository,
            DispatchWorkflowService workflowService,
            DispatchWorkerService dispatchWorkerService,
            Clock clock
    ) {
        this.outboxRepository = outboxRepository;
        this.workflowRepository = workflowRepository;
        this.workflowService = workflowService;
        this.dispatchWorkerService = dispatchWorkerService;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.outbox-poll-interval-ms:1000}")
    public void pollOutboxAndExhaustedRetries() {
        try {
            Instant now = Instant.now(clock);
            List<UUID> dueOutboxIds = outboxRepository.findClaimableEventIds(now, BATCH_LIMIT);
            for (UUID outboxId : dueOutboxIds) {
                dispatchWorkerService.processOutboxEvent(outboxId);
            }

            List<UUID> retryOrderIds = workflowRepository.findRetryableOrderIds(DispatchWorkflowStatus.EXHAUSTED, now);
            for (UUID orderId : retryOrderIds) {
                workflowService.enqueueExhaustedRetryIfDue(orderId)
                        .ifPresent(dispatchWorkerService::processOutboxEvent);
            }
        } catch (RuntimeException ex) {
            log.warn("Error in scheduled dispatch outbox poller: {}", ex.getMessage());
        }
    }
}
