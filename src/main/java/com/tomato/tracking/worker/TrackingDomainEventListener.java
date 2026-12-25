package com.tomato.tracking.worker;

import com.tomato.common.event.OrderStatusChangedEvent;
import com.tomato.common.event.RiderAssignedEvent;
import com.tomato.common.event.RiderLocationUpdatedEvent;
import com.tomato.tracking.service.TrackingEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class TrackingDomainEventListener {

    private final TrackingEventPublisher trackingEventPublisher;

    public TrackingDomainEventListener(TrackingEventPublisher trackingEventPublisher) {
        this.trackingEventPublisher = trackingEventPublisher;
    }

    @Async("trackingTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        trackingEventPublisher.publishOrderStatusChanged(event);
    }

    @Async("trackingTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRiderAssigned(RiderAssignedEvent event) {
        trackingEventPublisher.publishRiderAssigned(event);
    }

    @Async("trackingTaskExecutor")
    @EventListener
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        trackingEventPublisher.publishRiderLocationUpdate(event);
    }
}
