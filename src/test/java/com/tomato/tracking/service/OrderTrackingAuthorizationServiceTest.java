package com.tomato.tracking.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.tracking.metrics.TrackingMetrics;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OrderTrackingAuthorizationServiceTest {

    private final CustomerRepository customerRepository = mock(CustomerRepository.class);
    private final RestaurantRepository restaurantRepository = mock(RestaurantRepository.class);
    private final TrackingMetrics metrics = new TrackingMetrics(new SimpleMeterRegistry());
    private final OrderTrackingAuthorizationService authService =
            new OrderTrackingAuthorizationService(customerRepository, restaurantRepository, metrics);

    @Test
    void shouldAllowOwningCustomerOwningRestaurantAndAdminWhileRejectingRiderAndOtherOwners() {
        User custUser = buildUser("Cust", Role.CUSTOMER);
        Customer owningCustomer = new Customer(custUser);
        ReflectionTestUtils.setField(owningCustomer, "id", UUID.randomUUID());

        User otherCustUser = buildUser("Other Cust", Role.CUSTOMER);
        Customer otherCustomer = new Customer(otherCustUser);
        ReflectionTestUtils.setField(otherCustomer, "id", UUID.randomUUID());

        User restUser = buildUser("Rest", Role.RESTAURANT);
        Restaurant owningRest = new Restaurant(restUser, "Spice", "Addr", 19.87, 75.34);
        ReflectionTestUtils.setField(owningRest, "id", UUID.randomUUID());

        User otherRestUser = buildUser("Other Rest", Role.RESTAURANT);
        Restaurant otherRest = new Restaurant(otherRestUser, "Other", "Addr2", 19.88, 75.35);
        ReflectionTestUtils.setField(otherRest, "id", UUID.randomUUID());

        User riderUser = buildUser("Rider", Role.RIDER);
        User adminUser = buildUser("Admin", Role.ADMIN);

        Order order = new Order(
                owningCustomer, owningRest, OrderStatus.PLACED,
                new BigDecimal("400.00"), "INR", "Address", 19.89, 75.36, "k1"
        );
        ReflectionTestUtils.setField(order, "id", UUID.randomUUID());

        when(customerRepository.findByUserId(custUser.getId())).thenReturn(Optional.of(owningCustomer));
        when(customerRepository.findByUserId(otherCustUser.getId())).thenReturn(Optional.of(otherCustomer));
        when(restaurantRepository.findByUserId(restUser.getId())).thenReturn(Optional.of(owningRest));
        when(restaurantRepository.findByUserId(otherRestUser.getId())).thenReturn(Optional.of(otherRest));

        assertThatCode(() -> authService.authorizeOrderTrackingAccess(order, UserPrincipal.from(custUser)))
                .doesNotThrowAnyException();
        assertThatCode(() -> authService.authorizeOrderTrackingAccess(order, UserPrincipal.from(restUser)))
                .doesNotThrowAnyException();
        assertThatCode(() -> authService.authorizeOrderTrackingAccess(order, UserPrincipal.from(adminUser)))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> authService.authorizeOrderTrackingAccess(order, UserPrincipal.from(otherCustUser)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> authService.authorizeOrderTrackingAccess(order, UserPrincipal.from(otherRestUser)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> authService.authorizeOrderTrackingAccess(order, UserPrincipal.from(riderUser)))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    private User buildUser(String name, Role role) {
        User u = new User(name, name.toLowerCase().replace(" ", "") + "@test.com", "hash", role, "9876543210");
        ReflectionTestUtils.setField(u, "id", UUID.randomUUID());
        return u;
    }
}
