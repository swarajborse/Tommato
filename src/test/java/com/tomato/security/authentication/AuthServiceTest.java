package com.tomato.security.authentication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.DuplicateResourceException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.dto.RegisterRequest;
import com.tomato.security.jwt.JwtService;
import com.tomato.user.dto.UserResponse;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private CustomerRepository customerRepository;
    @Mock
    private RestaurantRepository restaurantRepository;
    @Mock
    private RiderRepository riderRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private AuthenticationManager authenticationManager;
    @Mock
    private JwtService jwtService;

    @InjectMocks
    private AuthService authService;

    @Test
    void shouldRejectPublicAdminRegistration() {
        RegisterRequest request = new RegisterRequest(
                "Hacker Admin", "admin@example.com", "StrongPassword123", "9876543210",
                Role.ADMIN, null, null, null, null, null
        );

        assertThatThrownBy(() -> authService.register(request))
                .isInstanceOf(ForbiddenOperationException.class);
        verifyNoInteractions(userRepository, customerRepository, restaurantRepository, riderRepository);
    }

    @Test
    void shouldRejectDuplicateEmailCaseInsensitively() {
        RegisterRequest request = new RegisterRequest(
                "Dup User", "Test@Example.com", "StrongPassword123", "9876543210",
                Role.CUSTOMER, null, null, null, null, null
        );
        when(userRepository.existsByEmailIgnoreCase("test@example.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.register(request))
                .isInstanceOf(DuplicateResourceException.class);
        verifyNoInteractions(customerRepository);
    }

    @Test
    void shouldRejectPartialRestaurantCoordinates() {
        RegisterRequest request = new RegisterRequest(
                "Owner", "owner@example.com", "StrongPassword123", "9876543210",
                Role.RESTAURANT, "Spice Hub", "MG Road", 18.52, null, null
        );
        when(userRepository.existsByEmailIgnoreCase("owner@example.com")).thenReturn(false);

        assertThatThrownBy(() -> authService.register(request))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(restaurantRepository);
    }

    @Test
    void shouldHashPasswordAndCreateCustomerProfile() {
        RegisterRequest request = new RegisterRequest(
                "Test Customer", "Customer@Example.com", "StrongPassword123", "9876543210",
                Role.CUSTOMER, null, null, null, null, null
        );
        when(userRepository.existsByEmailIgnoreCase("customer@example.com")).thenReturn(false);
        when(passwordEncoder.encode("StrongPassword123")).thenReturn("$2a$10$encoded");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
            return user;
        });

        UserResponse response = authService.register(request);

        assertThat(response.email()).isEqualTo("customer@example.com");
        assertThat(response.role()).isEqualTo(Role.CUSTOMER);
        verify(passwordEncoder).encode("StrongPassword123");
        verify(customerRepository).save(any(Customer.class));
    }

    @Test
    void shouldCreateRestaurantAndRiderProfiles() {
        RegisterRequest restReq = new RegisterRequest(
                "Owner", "rest@example.com", "StrongPassword123", "9876543211",
                Role.RESTAURANT, "Spice Hub", "123 Street", 18.52, 73.85, null
        );
        RegisterRequest riderReq = new RegisterRequest(
                "Rider", "rider@example.com", "StrongPassword123", "9876543212",
                Role.RIDER, null, null, null, null, 3
        );
        when(userRepository.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(passwordEncoder.encode(any())).thenReturn("$2a$10$encoded");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
            return user;
        });

        authService.register(restReq);
        authService.register(riderReq);

        verify(restaurantRepository).save(any(Restaurant.class));
        verify(riderRepository).save(any(Rider.class));
    }
}
