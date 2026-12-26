package com.tomato.user.repository;

import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByEmailIgnoreCase(String email);

    List<User> findByEmailIn(Collection<String> emails);

    boolean existsByEmailIgnoreCase(String email);

    long countByRole(Role role);
}
