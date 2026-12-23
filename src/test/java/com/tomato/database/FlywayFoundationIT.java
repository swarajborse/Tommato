package com.tomato.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@JdbcTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class FlywayFoundationIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Flyway flyway;

    @Test
    void shouldApplyInitialMigrationAndCreateCoreTables() {
        assertThat(flyway.info().applied()).hasSizeGreaterThanOrEqualTo(1);
        assertThat(flyway.info().applied()[0].getVersion().getVersion()).isEqualTo("1");

        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String.class
        );
        assertThat(tables).contains("users", "customers", "restaurants", "riders");
    }

    @Test
    void shouldEnforceCaseInsensitiveUniqueEmailConstraint() {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, role, phone, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
                userId, "Customer One", "customer1@example.com", "$2a$10$hashvalueplaceholder0000000000000000000000", "CUSTOMER", "9876543210", true
        );

        UUID duplicateUserId = UUID.randomUUID();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, role, phone, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
                duplicateUserId, "Customer Dup", "CUSTOMER1@example.com", "$2a$10$hashvalueplaceholder0000000000000000000000", "CUSTOMER", "9876543211", true
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldEnforceForeignKeyConstraints() {
        UUID orphanCustomerId = UUID.randomUUID();
        UUID unknownUserId = UUID.randomUUID();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO customers (id, user_id) VALUES (?, ?)",
                orphanCustomerId, unknownUserId
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldRejectInvalidRestaurantCoordinates() {
        UUID restaurantUserId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, role, phone, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
                restaurantUserId, "Rest Owner", "rest1@example.com", "$2a$10$hashvalueplaceholder0000000000000000000000", "RESTAURANT", "9876543212", true
        );

        UUID invalidRestId = UUID.randomUUID();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO restaurants (id, user_id, name, address, latitude, longitude) VALUES (?, ?, ?, ?, ?, ?)",
                invalidRestId, restaurantUserId, "Bad Geo", "Addr", 95.0, 73.0
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldRejectNonPositiveRiderCapacity() {
        UUID riderUserId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, role, phone, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
                riderUserId, "Rider One", "rider1@example.com", "$2a$10$hashvalueplaceholder0000000000000000000000", "RIDER", "9876543213", true
        );

        UUID invalidRiderId = UUID.randomUUID();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO riders (id, user_id, capacity) VALUES (?, ?, ?)",
                invalidRiderId, riderUserId, 0
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldStoreTimestampsInUtc() {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, role, phone, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
                userId, "UTC Check", "utc@example.com", "$2a$10$hashvalueplaceholder0000000000000000000000", "CUSTOMER", "9876543214", true
        );

        OffsetDateTime createdAt = jdbcTemplate.queryForObject(
                "SELECT created_at FROM users WHERE id = ?",
                OffsetDateTime.class,
                userId
        );
        assertThat(createdAt).isNotNull();
        assertThat(createdAt.getOffset()).isEqualTo(ZoneOffset.UTC);
    }
}
