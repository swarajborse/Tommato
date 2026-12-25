package com.tomato.tracking.service;

import com.tomato.common.event.OrderStatusChangedEvent;
import com.tomato.common.event.RiderAssignedEvent;
import com.tomato.common.event.RiderLocationUpdatedEvent;

public interface TrackingEventPublisher {

    void publishOrderStatusChanged(OrderStatusChangedEvent event);

    void publishRiderAssigned(RiderAssignedEvent event);

    void publishRiderLocationUpdate(RiderLocationUpdatedEvent event);
}
