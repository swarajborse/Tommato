package com.tomato.dispatch.repository;

import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DispatchWorkflowRepository extends JpaRepository<DispatchWorkflow, UUID> {

    Optional<DispatchWorkflow> findByOrderId(UUID orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM DispatchWorkflow w WHERE w.order.id = :orderId")
    Optional<DispatchWorkflow> findByOrderIdForUpdate(@Param("orderId") UUID orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM DispatchWorkflow w WHERE w.id = :id")
    Optional<DispatchWorkflow> findByIdForUpdate(@Param("id") UUID id);

    @Query("""
            SELECT w.order.id
            FROM DispatchWorkflow w
            WHERE w.status = :status
              AND w.nextRetryAt IS NOT NULL
              AND w.nextRetryAt <= :now
              AND w.currentAttempt < w.maxAttempts
            ORDER BY w.nextRetryAt ASC
            """)
    List<UUID> findRetryableOrderIds(
            @Param("status") DispatchWorkflowStatus status,
            @Param("now") Instant now
    );
}
