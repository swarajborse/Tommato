package com.tomato.dispatch.entity;

import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.order.entity.Order;
import com.tomato.rider.entity.Rider;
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
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dispatch_workflows")
public class DispatchWorkflow {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, unique = true)
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DispatchWorkflowStatus status;

    @Column(name = "current_attempt", nullable = false)
    private int currentAttempt = 0;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_rider_id")
    private Rider assignedRider;

    @Column(name = "round_started_at", nullable = false)
    private Instant roundStartedAt;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Column(name = "last_failure_reason", length = 500)
    private String lastFailureReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DispatchWorkflow() {
    }

    public DispatchWorkflow(Order order, DispatchWorkflowStatus status, int maxAttempts, Instant roundStartedAt) {
        this.order = order;
        this.status = status;
        this.currentAttempt = 0;
        this.maxAttempts = maxAttempts;
        this.roundStartedAt = roundStartedAt;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (this.roundStartedAt == null) {
            this.roundStartedAt = now;
        }
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public Order getOrder() {
        return order;
    }

    public DispatchWorkflowStatus getStatus() {
        return status;
    }

    public void setStatus(DispatchWorkflowStatus status) {
        this.status = status;
    }

    public int getCurrentAttempt() {
        return currentAttempt;
    }

    public void setCurrentAttempt(int currentAttempt) {
        this.currentAttempt = currentAttempt;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public Rider getAssignedRider() {
        return assignedRider;
    }

    public void setAssignedRider(Rider assignedRider) {
        this.assignedRider = assignedRider;
    }

    public Instant getRoundStartedAt() {
        return roundStartedAt;
    }

    public void setRoundStartedAt(Instant roundStartedAt) {
        this.roundStartedAt = roundStartedAt;
    }

    public Instant getNextRetryAt() {
        return nextRetryAt;
    }

    public void setNextRetryAt(Instant nextRetryAt) {
        this.nextRetryAt = nextRetryAt;
    }

    public String getLastFailureReason() {
        return lastFailureReason;
    }

    public void setLastFailureReason(String lastFailureReason) {
        this.lastFailureReason = lastFailureReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
