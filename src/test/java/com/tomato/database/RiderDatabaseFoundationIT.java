package com.tomato.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class RiderDatabaseFoundationIT extends BasePostgresIT {

    @Autowired
    private Flyway flyway;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    @AfterEach
    void cleanup() {
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldApplyV4MigrationAndDefaultNewRiderToOfflineZeroAssigned() {
        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(4);

        User riderUser = userRepository.save(
                new User("R1", "r1-db@example.com", "hash000000000000000000000000000000", Role.RIDER, "9876543210")
        );
        Rider saved = riderRepository.saveAndFlush(new Rider(riderUser, 2));

        assertThat(saved.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.OFFLINE);
        assertThat(saved.getAssignedOrderCount()).isZero();
        assertThat(saved.isOperationallyAvailable()).isTrue();
        assertThat(saved.getLastSeenAt()).isNull();
        assertThat(saved.getUpdatedAt()).isNotNull();
    }

    @Test
    void shouldEnforceAssignedOrderCountNotExceedingCapacityAndValidAvailabilityEnum() {
        User riderUser = userRepository.save(
                new User("R2", "r2-db@example.com", "hash000000000000000000000000000000", Role.RIDER, "9876543211")
        );
        Rider saved = riderRepository.saveAndFlush(new Rider(riderUser, 2));

        assertThatThrownBy(() ->
                jdbcTemplate.update("UPDATE riders SET assigned_order_count = 3 WHERE id = ?", saved.getId())
        ).isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() ->
                jdbcTemplate.update("UPDATE riders SET assigned_order_count = -1 WHERE id = ?", saved.getId())
        ).isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() ->
                jdbcTemplate.update("UPDATE riders SET availability_status = 'INVALID_STATE' WHERE id = ?", saved.getId())
        ).isInstanceOf(DataIntegrityViolationException.class);
    }
}
