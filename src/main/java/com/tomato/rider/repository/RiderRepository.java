package com.tomato.rider.repository;

import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderRepository extends JpaRepository<Rider, UUID> {

    Optional<Rider> findByUserId(UUID userId);

    List<Rider> findByUserIdIn(Collection<UUID> userIds);

    @Query("SELECT r FROM Rider r JOIN FETCH r.user WHERE r.id = :id")
    Optional<Rider> findWithUserById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Rider r JOIN FETCH r.user WHERE r.id = :id")
    Optional<Rider> findWithUserByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT r FROM Rider r JOIN FETCH r.user WHERE r.user.id = :userId")
    Optional<Rider> findWithUserByUserId(@Param("userId") UUID userId);

    @Query("SELECT r FROM Rider r JOIN FETCH r.user WHERE r.id IN :ids")
    List<Rider> findWithUserByIdIn(@Param("ids") Collection<UUID> ids);

    @Modifying
    @Query("""
            UPDATE Rider r
            SET r.availabilityStatus = :newStatus,
                r.updatedAt = :updatedAt
            WHERE r.id = :riderId
              AND r.active = true
              AND r.operationallyAvailable = true
              AND r.availabilityStatus <> :newStatus
            """)
    int syncOnlineTransition(
            @Param("riderId") UUID riderId,
            @Param("newStatus") RiderAvailabilityStatus newStatus,
            @Param("updatedAt") Instant updatedAt
    );

    @Modifying
    @Query("""
            UPDATE Rider r
            SET r.availabilityStatus = com.tomato.rider.enums.RiderAvailabilityStatus.OFFLINE,
                r.updatedAt = :updatedAt
            WHERE r.id IN :riderIds
              AND r.availabilityStatus <> com.tomato.rider.enums.RiderAvailabilityStatus.OFFLINE
            """)
    int markRidersOfflineBatch(@Param("riderIds") Collection<UUID> riderIds, @Param("updatedAt") Instant updatedAt);
}
