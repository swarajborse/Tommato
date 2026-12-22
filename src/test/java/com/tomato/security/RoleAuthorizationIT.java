package com.tomato.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class RoleAuthorizationIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private RiderRepository riderRepository;

    @BeforeEach
    void cleanDatabase() {
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldEnforceRoleBasedAccessAcrossAllFourRoles() throws Exception {
        String customerToken = registerAndLogin("Customer One", "cust-rbac@example.com", "CUSTOMER");
        String restaurantToken = registerAndLogin("Restaurant One", "rest-rbac@example.com", "RESTAURANT");
        String riderToken = registerAndLogin("Rider One", "rider-rbac@example.com", "RIDER");
        String adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        // Authorized own-role endpoints
        mockMvc.perform(get("/api/customers/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(get("/api/restaurants/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(get("/api/riders/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(get("/api/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // Cross-role rejections
        mockMvc.perform(get("/api/riders/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/restaurants/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/customers/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        // Unauthenticated protected requests rejected
        mockMvc.perform(get("/api/customers/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/restaurants/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/riders/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/users")).andExpect(status().isUnauthorized());
    }

    @Test
    void shouldPreventUserFromModifyingOwnRoleDuringProfileUpdate() throws Exception {
        String customerToken = registerAndLogin("Customer Two", "cust-role@example.com", "CUSTOMER");

        mockMvc.perform(patch("/api/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Updated Customer",
                                "phone", "9876543299",
                                "role", "ADMIN"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Updated Customer"))
                .andExpect(jsonPath("$.data.role").value("CUSTOMER"));

        User updated = userRepository.findByEmailIgnoreCase("cust-role@example.com").orElseThrow();
        assertThat(updated.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(updated.getName()).isEqualTo("Updated Customer");
    }

    @Test
    void shouldAllowRestaurantAndRiderOwnersToUpdateTheirOwnProfiles() throws Exception {
        String restaurantToken = registerAndLogin("Owner Update", "rest-update@example.com", "RESTAURANT");
        String riderToken = registerAndLogin("Rider Update", "rider-update@example.com", "RIDER");

        mockMvc.perform(put("/api/restaurants/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Tomato Kitchen",
                                "address", "42 Residency Road",
                                "latitude", 18.5204,
                                "longitude", 73.8567
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restaurantName").value("Tomato Kitchen"))
                .andExpect(jsonPath("$.data.latitude").value(18.5204));

        mockMvc.perform(put("/api/riders/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"capacity\": 5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.capacity").value(5));
    }

    private String registerAndLogin(String name, String email, String role) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "email", email,
                                "password", "StrongPassword123",
                                "phone", "9876543210",
                                "role", role
                        ))))
                .andExpect(status().isCreated());
        return login(email, "StrongPassword123");
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("accessToken")
                .asText();
    }
}
