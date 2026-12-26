package com.tomato.restaurant.repository;

import com.tomato.restaurant.entity.Restaurant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RestaurantRepository extends JpaRepository<Restaurant, UUID> {

    Optional<Restaurant> findByUserId(UUID userId);

    List<Restaurant> findByUserIdIn(Collection<UUID> userIds);
}
