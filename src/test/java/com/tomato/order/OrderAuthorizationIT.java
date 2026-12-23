package com.tomato.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class OrderAuthorizationIT extends BasePostgresIT {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private OrderIdempotencyRepository orderIdempotencyRepository;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderItemRepository orderItemRepository;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private RestaurantRepository restaurantRepository;
    @Autowired
    private RiderRepository riderRepository;
    @Autowired
    private UserRepository userRepository;

    private String customerAToken;
    private String customerBToken;
    private String restaurantAToken;
    private String restaurantBToken;
    private String riderToken;
    private String adminToken;
    private UUID orderId;

    @BeforeEach
    void setUp() throws Exception {
        cleanup();

        customerAToken = registerAndLogin("Customer A", "auth-cust-a@example.com", "CUSTOMER");
        customerBToken = registerAndLogin("Customer B", "auth-cust-b@example.com", "CUSTOMER");
        restaurantAToken = registerAndLogin("Rest A", "auth-rest-a@example.com", "RESTAURANT");
        restaurantBToken = registerAndLogin("Rest B", "auth-rest-b@example.com", "RESTAURANT");
        riderToken = registerAndLogin("Rider A", "auth-rider-a@example.com", "RIDER");
        adminToken = login(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);

        var restAUser = userRepository.findByEmailIgnoreCase("auth-rest-a@example.com").orElseThrow();
        UUID restaurantAId = restaurantRepository.findByUserId(restAUser.getId()).orElseThrow().getId();

        String payload = """
                {
                  "restaurant_id": "%s",
                  "items": [{"item_name": "Biryani", "quantity": 1, "unit_price": 320.00}],
                  "delivery_address": "Owner Verification Road",
                  "delivery_latitude": 19.8762,
                  "delivery_longitude": 75.3433
                }
                """.formatted(restaurantAId);

        MvcResult result = mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken)
                        .header("Idempotency-Key", "auth-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();

        orderId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("id").asText());
    }

    @AfterEach
    void cleanup() {
        orderIdempotencyRepository.deleteAll();
        orderStatusHistoryRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void shouldEnforceOrderReadAndMutationOwnershipAndRejectUnauthorizedCallers() throws Exception {
        // Owning customer accesses order and history
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(orderId.toString()))
                .andExpect(jsonPath("$.data.status").value("PLACED"))
                .andExpect(jsonPath("$.data.total").value(320.00));

        mockMvc.perform(get("/api/orders/" + orderId + "/history")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        // Non-owning customer gets consistent non-disclosing 404
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\"}"))
                .andExpect(status().isNotFound());

        // Owning restaurant accesses order
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(orderId.toString()));

        // Non-owning restaurant gets consistent non-disclosing 404
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACCEPTED\"}"))
                .andExpect(status().isNotFound());

        // Admin accesses any order
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(orderId.toString()));

        // Rider forbidden in Phase 2
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken))
                .andExpect(status().isForbidden());

        // Unauthenticated requests rejected (401)
        mockMvc.perform(get("/api/orders/" + orderId)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"CANCELLED\"}"))
                .andExpect(status().isUnauthorized());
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
