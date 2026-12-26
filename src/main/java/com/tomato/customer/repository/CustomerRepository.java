package com.tomato.customer.repository;

import com.tomato.customer.entity.Customer;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    Optional<Customer> findByUserId(UUID userId);

    List<Customer> findByUserIdIn(Collection<UUID> userIds);
}
