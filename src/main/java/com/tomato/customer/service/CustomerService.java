package com.tomato.customer.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.dto.CustomerProfileResponse;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerService {

    private final CustomerRepository customerRepository;

    public CustomerService(CustomerRepository customerRepository) {
        this.customerRepository = customerRepository;
    }

    @Transactional(readOnly = true)
    public CustomerProfileResponse getProfileByUserId(UUID userId) {
        Customer customer = customerRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer profile not found"));
        return CustomerProfileResponse.from(customer);
    }
}
