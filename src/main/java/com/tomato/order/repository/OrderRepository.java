package com.tomato.order.repository;

import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @EntityGraph(attributePaths = {"items", "customer", "restaurant", "assignedRider"})
    Optional<Order> findWithItemsById(UUID id);

    @EntityGraph(attributePaths = {"customer", "restaurant", "assignedRider"})
    Optional<Order> findWithTrackingAssociationsById(UUID id);

    @EntityGraph(attributePaths = {"restaurant"})
    List<Order> findByAssignedRiderIdAndStatusIn(UUID riderId, Collection<OrderStatus> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @Query("""
            SELECT COUNT(o) FROM Order o
            JOIN o.restaurant r
            WHERE o.status = com.tomato.order.enums.OrderStatus.READY
              AND o.assignedRider IS NULL
              AND r.latitude BETWEEN :minLat AND :maxLat
              AND r.longitude BETWEEN :minLng AND :maxLng
            """)
    long countUnassignedReadyOrdersInBoundingBox(
            @Param("minLat") double minLat,
            @Param("maxLat") double maxLat,
            @Param("minLng") double minLng,
            @Param("maxLng") double maxLng
    );
}
