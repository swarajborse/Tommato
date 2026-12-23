package com.tomato.order.repository;

import com.tomato.order.entity.OrderIdempotency;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderIdempotencyRepository extends JpaRepository<OrderIdempotency, UUID> {

    Optional<OrderIdempotency> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);
}
