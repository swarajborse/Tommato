package com.tomato.dispatch.service;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.order.entity.Order;
import com.tomato.order.service.OrderDispatchHook;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationStore;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class DefaultOrderDispatchHook implements OrderDispatchHook {

    private static final Logger log = LoggerFactory.getLogger(DefaultOrderDispatchHook.class);

    private final DispatchWorkflowService dispatchWorkflowService;
    private final RiderRepository riderRepository;
    private final RiderLocationStore riderLocationStore;
    private final RiderLocationProperties riderLocationProperties;
    private final EntityManager entityManager;
    private final Clock clock;

    public DefaultOrderDispatchHook(
            DispatchWorkflowService dispatchWorkflowService,
            RiderRepository riderRepository,
            RiderLocationStore riderLocationStore,
            RiderLocationProperties riderLocationProperties,
            EntityManager entityManager,
            Clock clock
    ) {
        this.dispatchWorkflowService = dispatchWorkflowService;
        this.riderRepository = riderRepository;
        this.riderLocationStore = riderLocationStore;
        this.riderLocationProperties = riderLocationProperties;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    @Override
    public void onOrderReady(Order order) {
        dispatchWorkflowService.enqueueOrderReadyDispatch(order);
    }

    @Override
    public void onOrderCancelled(Order order, String reason) {
        dispatchWorkflowService.cancelWorkflowForCancelledOrder(order, reason);
        releaseRiderCapacityIfNeeded(order);
    }

    @Override
    public void onOrderDelivered(Order order) {
        releaseRiderCapacityIfNeeded(order);
    }

    private void releaseRiderCapacityIfNeeded(Order order) {
        if (order.getAssignedRider() == null || order.isCapacityReleased()) {
            return;
        }
        Rider lockedRider = riderRepository.findWithUserByIdForUpdate(order.getAssignedRider().getId())
                .orElse(null);
        order.setCapacityReleased(true);
        if (lockedRider == null) {
            return;
        }
        // Re-read committed state under the held FOR UPDATE lock so an earlier unlocked lookup
        // (e.g., OrderStatusService caller check) cannot cause a stale L1 cache lost update.
        entityManager.refresh(lockedRider, LockModeType.PESSIMISTIC_WRITE);
        int current = lockedRider.getAssignedOrderCount() != null ? lockedRider.getAssignedOrderCount() : 0;
        if (current > 0) {
            lockedRider.setAssignedOrderCount(current - 1);
        }
        if (lockedRider.isActive()
                && lockedRider.getUser().isActive()
                && lockedRider.isOperationallyAvailable()
                && lockedRider.getAvailabilityStatus() == RiderAvailabilityStatus.BUSY
                && lockedRider.hasRemainingCapacity()) {
            lockedRider.setAvailabilityStatus(RiderAvailabilityStatus.AVAILABLE);
            riderRepository.saveAndFlush(lockedRider);
            syncRedisAvailabilityAfterCommit(lockedRider.getId(), RiderAvailabilityStatus.AVAILABLE);
        } else {
            riderRepository.saveAndFlush(lockedRider);
        }
    }

    private void syncRedisAvailabilityAfterCommit(UUID riderId, RiderAvailabilityStatus newStatus) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            updateRedisAvailabilitySafely(riderId, newStatus);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                updateRedisAvailabilitySafely(riderId, newStatus);
            }
        });
    }

    private void updateRedisAvailabilitySafely(UUID riderId, RiderAvailabilityStatus newStatus) {
        try {
            riderLocationStore.getLastSeen(riderId).ifPresent(lastSeen -> {
                if (lastSeen.isAfter(Instant.now(clock).minusSeconds(riderLocationProperties.maxAgeSeconds()))) {
                    riderLocationStore.updateAvailabilityOnly(riderId, newStatus);
                }
            });
        } catch (ServiceUnavailableException ex) {
            log.warn("Could not refresh Redis availability after capacity release for riderId={}: {}",
                    riderId, ex.getMessage());
        }
    }
}
