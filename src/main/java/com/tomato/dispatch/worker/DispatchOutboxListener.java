package com.tomato.dispatch.worker;

import com.tomato.dispatch.dto.OrderReadyOutboxSignal;
import com.tomato.dispatch.service.DispatchWorkerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@ConditionalOnProperty(
        name = "tomato.dispatch.worker-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class DispatchOutboxListener {

    private static final Logger log = LoggerFactory.getLogger(DispatchOutboxListener.class);

    private final DispatchWorkerService dispatchWorkerService;

    public DispatchOutboxListener(DispatchWorkerService dispatchWorkerService) {
        this.dispatchWorkerService = dispatchWorkerService;
    }

    @Async("dispatchTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutboxEventSignaled(OrderReadyOutboxSignal signal) {
        log.debug("Async fast-path dispatch wakeup for orderId={} outboxEventId={}", signal.orderId(), signal.outboxEventId());
        dispatchWorkerService.processOutboxEvent(signal.outboxEventId());
    }
}
