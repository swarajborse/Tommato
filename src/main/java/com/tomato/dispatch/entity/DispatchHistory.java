package com.tomato.dispatch.entity;

import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.order.entity.Order;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dispatch_history")
public class DispatchHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "workflow_id", nullable = false)
    private DispatchWorkflow workflow;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Column(name = "offer_id")
    private UUID offerId;

    @Column(name = "rider_id")
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 64)
    private DispatchHistoryEventType eventType;

    @Column(length = 500)
    private String details;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DispatchHistory() {
    }

    public DispatchHistory(
            DispatchWorkflow workflow,
            Order order,
            UUID offerId,
            UUID riderId,
            DispatchHistoryEventType eventType,
            String details
    ) {
        this.workflow = workflow;
        this.order = order;
        this.offerId = offerId;
        this.riderId = riderId;
        this.eventType = eventType;
        this.details = details;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public DispatchWorkflow getWorkflow() {
        return workflow;
    }

    public Order getOrder() {
        return order;
    }

    public UUID getOfferId() {
        return offerId;
    }

    public UUID getRiderId() {
        return riderId;
    }

    public DispatchHistoryEventType getEventType() {
        return eventType;
    }

    public String getDetails() {
        return details;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
