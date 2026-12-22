package com.tomato.admin.bootstrap;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class AdminBootstrapServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordEncoder passwordEncoder;

    @Test
    void shouldSkipWhenAdminCredentialsAreMissing() {
        AdminBootstrapService service = new AdminBootstrapService(
                new AdminBootstrapProperties("", "", "Admin"),
                userRepository,
                passwordEncoder
        );

        service.bootstrapAdminIfConfigured();

        verifyNoInteractions(userRepository, passwordEncoder);
    }

    @Test
    void shouldCreateAdminWhenConfiguredAndNotPresent() {
        AdminBootstrapService service = new AdminBootstrapService(
                new AdminBootstrapProperties("admin@tomato.test", "StrongAdminPass123", "Root Admin"),
                userRepository,
                passwordEncoder
        );
        when(userRepository.findByEmailIgnoreCase("admin@tomato.test")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("StrongAdminPass123")).thenReturn("$2a$10$hash");

        service.bootstrapAdminIfConfigured();

        verify(userRepository).save(any(User.class));
    }

    @Test
    void shouldBeIdempotentWhenAdminAlreadyExists() {
        AdminBootstrapService service = new AdminBootstrapService(
                new AdminBootstrapProperties("admin@tomato.test", "StrongAdminPass123", "Root Admin"),
                userRepository,
                passwordEncoder
        );
        User existingAdmin = new User("Root Admin", "admin@tomato.test", "$2a$10$hash", Role.ADMIN, null);
        when(userRepository.findByEmailIgnoreCase("admin@tomato.test")).thenReturn(Optional.of(existingAdmin));

        service.bootstrapAdminIfConfigured();

        verify(userRepository, never()).save(any());
    }

    @Test
    void shouldRefuseToElevateNonAdminAccount() {
        AdminBootstrapService service = new AdminBootstrapService(
                new AdminBootstrapProperties("user@tomato.test", "StrongAdminPass123", "Root Admin"),
                userRepository,
                passwordEncoder
        );
        User existingCustomer = new User("Customer", "user@tomato.test", "$2a$10$hash", Role.CUSTOMER, "9876543210");
        when(userRepository.findByEmailIgnoreCase("user@tomato.test")).thenReturn(Optional.of(existingCustomer));

        assertThatThrownBy(service::bootstrapAdminIfConfigured)
                .isInstanceOf(IllegalStateException.class);
    }
}
