package com.tomato.security.authentication;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.DuplicateResourceException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.UnauthorizedException;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.dto.AuthResponse;
import com.tomato.security.authentication.dto.LoginRequest;
import com.tomato.security.authentication.dto.RegisterRequest;
import com.tomato.security.jwt.JwtService;
import com.tomato.user.dto.UserResponse;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.util.Locale;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AuthService {

    private static final int DEFAULT_RIDER_CAPACITY = 1;

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;

    public AuthService(
            UserRepository userRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            PasswordEncoder passwordEncoder,
            AuthenticationManager authenticationManager,
            JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {
        if (request.role() == Role.ADMIN) {
            throw new ForbiddenOperationException("Public registration is not permitted for ADMIN role");
        }

        String normalizedEmail = normalizeEmail(request.email());
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new DuplicateResourceException("An account with this email already exists");
        }

        validateCoordinatePair(request.latitude(), request.longitude());

        String passwordHash = passwordEncoder.encode(request.password());
        User user = new User(
                request.name().trim(),
                normalizedEmail,
                passwordHash,
                request.role(),
                request.phone().trim()
        );
        User savedUser = userRepository.save(user);

        createRoleProfile(savedUser, request);
        return UserResponse.from(savedUser);
    }

    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(normalizedEmail, request.password())
            );
        } catch (DisabledException ex) {
            throw new UnauthorizedException("User account is inactive");
        } catch (BadCredentialsException ex) {
            throw new UnauthorizedException("Invalid email or password");
        }

        UserPrincipal principal = (UserPrincipal) authentication.getPrincipal();
        String token = jwtService.generateToken(principal);
        return new AuthResponse(
                token,
                "Bearer",
                jwtService.getExpirationSeconds(),
                jwtService.calculateExpirationInstant(),
                principal.getId(),
                principal.getName(),
                principal.getEmail(),
                principal.getRole()
        );
    }

    private void createRoleProfile(User user, RegisterRequest request) {
        switch (user.getRole()) {
            case CUSTOMER -> customerRepository.save(new Customer(user));
            case RESTAURANT -> {
                String restaurantName = StringUtils.hasText(request.restaurantName())
                        ? request.restaurantName().trim()
                        : user.getName();
                String address = StringUtils.hasText(request.address())
                        ? request.address().trim()
                        : null;
                restaurantRepository.save(new Restaurant(
                        user,
                        restaurantName,
                        address,
                        request.latitude(),
                        request.longitude()
                ));
            }
            case RIDER -> {
                int capacity = request.capacity() != null ? request.capacity() : DEFAULT_RIDER_CAPACITY;
                riderRepository.save(new Rider(user, capacity));
            }
            case ADMIN -> throw new ForbiddenOperationException("Public registration is not permitted for ADMIN role");
        }
    }

    private void validateCoordinatePair(Double latitude, Double longitude) {
        if ((latitude == null) != (longitude == null)) {
            throw new BadRequestException("Latitude and longitude must both be provided together");
        }
        if (latitude != null && (!Double.isFinite(latitude) || !Double.isFinite(longitude))) {
            throw new BadRequestException("Latitude and longitude must be finite numbers");
        }
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
