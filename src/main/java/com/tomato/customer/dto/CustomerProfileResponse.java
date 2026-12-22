package com.tomato.customer.dto;

import com.tomato.customer.entity.Customer;
import com.tomato.user.dto.UserResponse;
import java.time.Instant;
import java.util.UUID;

public record CustomerProfileResponse(
        UUID customerId,
        UserResponse user,
        Instant createdAt
) {
    public static CustomerProfileResponse from(Customer customer) {
        return new CustomerProfileResponse(
                customer.getId(),
                UserResponse.from(customer.getUser()),
                customer.getCreatedAt()
        );
    }
}
