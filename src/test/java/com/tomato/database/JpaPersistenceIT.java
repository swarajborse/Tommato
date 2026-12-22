package com.tomato.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

class JpaPersistenceIT extends BasePostgresIT {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private RiderRepository riderRepository;

    @BeforeEach
    void cleanNonAdminUsers() {
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldPersistAndQueryUserAndRoleEntityRelationships() {
        User customerUser = userRepository.save(
                new User("Customer Entity", "cust-jpa@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.CUSTOMER, "9876543210")
        );
        Customer customer = customerRepository.save(new Customer(customerUser));

        User restaurantUser = userRepository.save(
                new User("Rest Entity", "rest-jpa@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.RESTAURANT, "9876543211")
        );
        Restaurant restaurant = restaurantRepository.save(
                new Restaurant(restaurantUser, "Biryani House", "12 Park St", 18.5204, 73.8567)
        );

        User riderUser = userRepository.save(
                new User("Rider Entity", "rider-jpa@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.RIDER, "9876543212")
        );
        Rider rider = riderRepository.save(new Rider(riderUser, 3));

        assertThat(customerRepository.findByUserId(customerUser.getId()))
                .isPresent()
                .get()
                .satisfies(found -> assertThat(found.getId()).isEqualTo(customer.getId()));
        assertThat(restaurantRepository.findByUserId(restaurantUser.getId()))
                .isPresent()
                .get()
                .satisfies(found -> {
                    assertThat(found.getId()).isEqualTo(restaurant.getId());
                    assertThat(found.getLatitude()).isEqualTo(18.5204);
                    assertThat(found.getLongitude()).isEqualTo(73.8567);
                });
        assertThat(riderRepository.findByUserId(riderUser.getId()))
                .isPresent()
                .get()
                .satisfies(found -> {
                    assertThat(found.getId()).isEqualTo(rider.getId());
                    assertThat(found.getCapacity()).isEqualTo(3);
                });
    }

    @Test
    void shouldEnforceUniqueUserForeignKeyOnProfileTables() {
        User user = userRepository.save(
                new User("Single Profile", "single@example.com", "$2a$10$hash00000000000000000000000000000000000", Role.CUSTOMER, "9876543210")
        );
        customerRepository.save(new Customer(user));

        assertThatThrownBy(() -> customerRepository.saveAndFlush(new Customer(user)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
