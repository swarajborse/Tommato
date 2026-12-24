package com.tomato.dispatch.repository;

import com.tomato.dispatch.entity.DispatchHistory;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DispatchHistoryRepository extends JpaRepository<DispatchHistory, UUID> {

    List<DispatchHistory> findByOrderIdOrderByCreatedAtAscIdAsc(UUID orderId);
}
