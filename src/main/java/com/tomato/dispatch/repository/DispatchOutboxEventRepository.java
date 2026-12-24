package com.tomato.dispatch.repository;

import com.tomato.dispatch.entity.DispatchOutboxEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DispatchOutboxEventRepository extends JpaRepository<DispatchOutboxEvent, UUID> {

    Optional<DispatchOutboxEvent> findByDedupeKey(String dedupeKey);

    List<DispatchOutboxEvent> findByOrderIdOrderByCreatedAtAsc(UUID orderId);

    @Query(value = """
            SELECT id
            FROM dispatch_outbox_events
            WHERE (status = 'PENDING' AND next_attempt_at <= :now)
               OR (status = 'PROCESSING' AND locked_until IS NOT NULL AND locked_until <= :now)
            ORDER BY created_at ASC
            LIMIT :batchLimit
            """, nativeQuery = true)
    List<UUID> findClaimableEventIds(@Param("now") Instant now, @Param("batchLimit") int batchLimit);

    @Query(value = """
            SELECT *
            FROM dispatch_outbox_events
            WHERE id = :id
              AND (
                (status = 'PENDING' AND next_attempt_at <= :now)
                OR (status = 'PROCESSING' AND locked_until IS NOT NULL AND locked_until <= :now)
              )
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<DispatchOutboxEvent> claimByIdForUpdateSkipLocked(@Param("id") UUID id, @Param("now") Instant now);
}
