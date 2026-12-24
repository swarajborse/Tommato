package com.tomato.dispatch.repository;

import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, UUID> {

    @Query("""
            SELECT o FROM DispatchOffer o
            JOIN FETCH o.order ord
            JOIN FETCH ord.restaurant
            WHERE o.rider.id = :riderId
              AND o.status = :status
              AND o.expiresAt > :now
            ORDER BY o.createdAt ASC
            """)
    List<DispatchOffer> findActionableOffersForRider(
            @Param("riderId") UUID riderId,
            @Param("status") DispatchOfferStatus status,
            @Param("now") Instant now
    );

    @Query("""
            SELECT o FROM DispatchOffer o
            JOIN FETCH o.workflow
            JOIN FETCH o.order
            JOIN FETCH o.rider
            WHERE o.id = :offerId
            """)
    Optional<DispatchOffer> findWithAssociationsById(@Param("offerId") UUID offerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOffer o WHERE o.id = :offerId")
    Optional<DispatchOffer> findByIdForUpdate(@Param("offerId") UUID offerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOffer o WHERE o.order.id = :orderId AND o.status = :status")
    Optional<DispatchOffer> findByOrderIdAndStatusForUpdate(
            @Param("orderId") UUID orderId,
            @Param("status") DispatchOfferStatus status
    );

    boolean existsByOrderIdAndStatusIn(UUID orderId, Collection<DispatchOfferStatus> statuses);

    @Query("""
            SELECT DISTINCT o.rider.id
            FROM DispatchOffer o
            WHERE o.order.id = :orderId
              AND (
                o.status = com.tomato.dispatch.enums.DispatchOfferStatus.REJECTED
                OR o.status = com.tomato.dispatch.enums.DispatchOfferStatus.PENDING
                OR o.status = com.tomato.dispatch.enums.DispatchOfferStatus.ACCEPTED
                OR o.createdAt >= :roundStartedAt
              )
            """)
    List<UUID> findExcludedRiderIdsForOrderRound(
            @Param("orderId") UUID orderId,
            @Param("roundStartedAt") Instant roundStartedAt
    );

    @Query("""
            SELECT o.id
            FROM DispatchOffer o
            WHERE o.status = com.tomato.dispatch.enums.DispatchOfferStatus.PENDING
              AND o.expiresAt <= :now
            ORDER BY o.expiresAt ASC
            """)
    List<UUID> findExpiredPendingOfferIds(@Param("now") Instant now);

    List<DispatchOffer> findByOrderIdOrderByAttemptNumberAsc(UUID orderId);
}
