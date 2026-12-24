package com.tomato.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class BasePostgresIT {

    protected static final String TEST_JWT_SECRET =
            "tomato-integration-test-secret-key-at-least-32-bytes-long-2026";
    protected static final String TEST_ADMIN_EMAIL = "bootstrap-admin@tomatolive.test";
    protected static final String TEST_ADMIN_PASSWORD = "AdminBootstrapPass123";
    protected static final String TEST_WEBHOOK_SECRET = "test-webhook-signing-secret-2026";

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("app.jwt.secret", () -> TEST_JWT_SECRET);
        registry.add("app.jwt.expiration-ms", () -> "3600000");
        registry.add("app.admin.email", () -> TEST_ADMIN_EMAIL);
        registry.add("app.admin.password", () -> TEST_ADMIN_PASSWORD);
        registry.add("app.admin.name", () -> "Test Root Admin");
        registry.add("app.payment.webhook.secret", () -> TEST_WEBHOOK_SECRET);
        registry.add("app.payment.webhook.tolerance-seconds", () -> "300");
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }
}
