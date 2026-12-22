package com.tomato.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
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
class ValidationAndErrorHandlingIT extends BasePostgresIT {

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
    void shouldRejectInvalidRegistrationInputsWithStandardValidationEnvelope() throws Exception {
        // Invalid email
        performInvalidRegister(Map.of(
                "name", "Test User", "email", "not-an-email", "password", "StrongPassword123",
                "phone", "9876543210", "role", "CUSTOMER"
        ));

        // Empty name
        performInvalidRegister(Map.of(
                "name", "   ", "email", "valid@example.com", "password", "StrongPassword123",
                "phone", "9876543210", "role", "CUSTOMER"
        ));

        // Weak password
        performInvalidRegister(Map.of(
                "name", "Test User", "email", "valid@example.com", "password", "weakpass",
                "phone", "9876543210", "role", "CUSTOMER"
        ));

        // Invalid phone
        performInvalidRegister(Map.of(
                "name", "Test User", "email", "valid@example.com", "password", "StrongPassword123",
                "phone", "1234", "role", "CUSTOMER"
        ));

        // Invalid coordinates
        performInvalidRegister(Map.of(
                "name", "Owner", "email", "owner-bad@example.com", "password", "StrongPassword123",
                "phone", "9876543210", "role", "RESTAURANT", "latitude", 95.0, "longitude", 73.0
        ));
        performInvalidRegister(Map.of(
                "name", "Owner", "email", "owner-bad2@example.com", "password", "StrongPassword123",
                "phone", "9876543210", "role", "RESTAURANT", "latitude", 18.5, "longitude", -185.0
        ));

        // Invalid rider capacity
        performInvalidRegister(Map.of(
                "name", "Rider", "email", "rider-bad@example.com", "password", "StrongPassword123",
                "phone", "9876543210", "role", "RIDER", "capacity", 0
        ));

        // Missing required fields
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.details").isArray())
                .andExpect(jsonPath("$.error.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.error.path").value("/api/auth/register"));
    }

    @Test
    void shouldRejectInvalidRestaurantAndRiderProfileUpdatesAndMalformedRequests() throws Exception {
        String restToken = registerAndLogin("Rest User", "rest-val@example.com", "RESTAURANT");
        String riderToken = registerAndLogin("Rider User", "rider-val@example.com", "RIDER");

        // Invalid coordinates on restaurant update
        mockMvc.perform(put("/api/restaurants/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Spice Hub",
                                "address", "MG Road",
                                "latitude", -91.0,
                                "longitude", 73.8
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        // Invalid capacity on rider update
        mockMvc.perform(put("/api/riders/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"capacity\": -3}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        // Malformed JSON / unknown role enum
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Test\",\"role\":\"SUPER_GOD\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        // Unknown endpoint returns structured 404
        mockMvc.perform(get("/api/does-not-exist")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.error.path").value("/api/does-not-exist"));
    }

    private void performInvalidRegister(Map<String, Object> payload) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.details").isNotEmpty())
                .andExpect(jsonPath("$.error.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.error.path").value("/api/auth/register"));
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

        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "StrongPassword123"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("accessToken")
                .asText();
    }
}
