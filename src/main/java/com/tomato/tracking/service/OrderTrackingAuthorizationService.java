package com.tomato.tracking.service;

import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.tracking.metrics.TrackingMetrics;
import com.tomato.user.enums.Role;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class OrderTrackingAuthorizationService {

    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final TrackingMetrics metrics;

    public OrderTrackingAuthorizationService(
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            TrackingMetrics metrics
    ) {
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.metrics = metrics;
    }

    public void assertRoleAllowedToAttemptTracking(UserPrincipal principal) {
        if (principal == null) {
            metrics.recordAuthFailure();
            throw new ForbiddenOperationException("Authentication is required to access order tracking");
        }
        Role role = principal.getRole();
        if (role == Role.RIDER) {
            metrics.recordAuthFailure();
            throw new ForbiddenOperationException("Riders are not permitted to access customer order tracking streams");
        }
        if (role != Role.CUSTOMER && role != Role.RESTAURANT && role != Role.ADMIN) {
            metrics.recordAuthFailure();
            throw new ForbiddenOperationException("Role is not permitted to access order tracking");
        }
    }

    public void authorizeOrderTrackingAccess(Order order, UserPrincipal principal) {
        assertRoleAllowedToAttemptTracking(principal);
        Role role = principal.getRole();
        if (role == Role.ADMIN) {
            return;
        }
        if (role == Role.CUSTOMER) {
            UUID customerId = customerRepository.findByUserId(principal.getId())
                    .map(c -> c.getId())
                    .orElse(null);
            if (customerId == null || !order.getCustomer().getId().equals(customerId)) {
                metrics.recordAuthFailure();
                throw new ResourceNotFoundException("Order not found");
            }
            return;
        }
        if (role == Role.RESTAURANT) {
            UUID restaurantId = restaurantRepository.findByUserId(principal.getId())
                    .map(r -> r.getId())
                    .orElse(null);
            if (restaurantId == null || !order.getRestaurant().getId().equals(restaurantId)) {
                metrics.recordAuthFailure();
                throw new ResourceNotFoundException("Order not found");
            }
            return;
        }
        metrics.recordAuthFailure();
        throw new ForbiddenOperationException("Role is not permitted to access order tracking");
    }
}
