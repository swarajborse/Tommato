package com.tomato.payment.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.exception.InvalidOrderStateTransitionException;
import com.tomato.order.repository.OrderRepository;
import com.tomato.payment.dto.InitiatePaymentRequest;
import com.tomato.payment.dto.PaymentInitiationResult;
import com.tomato.payment.dto.PaymentResponse;
import com.tomato.payment.entity.Payment;
import com.tomato.payment.enums.PaymentStatus;
import com.tomato.payment.exception.PaymentProcessingConflictException;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.enums.Role;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final PaymentProvider paymentProvider;
    private final PaymentMapper paymentMapper;

    public PaymentService(
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            PaymentProvider paymentProvider,
            PaymentMapper paymentMapper
    ) {
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.paymentProvider = paymentProvider;
        this.paymentMapper = paymentMapper;
    }

    @Transactional
    public PaymentInitiationOutcome initiatePayment(InitiatePaymentRequest request, UserPrincipal principal) {
        UUID customerId = customerRepository.findByUserId(principal.getId())
                .map(c -> c.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Customer profile not found"));

        Order order = orderRepository.findByIdForUpdate(request.orderId())
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        if (!order.getCustomer().getId().equals(customerId)) {
            throw new ResourceNotFoundException("Order not found");
        }
        if (order.getStatus() != OrderStatus.PLACED) {
            throw new InvalidOrderStateTransitionException(
                    "Payment can only be initiated for PLACED orders (current status: " + order.getStatus() + ")"
            );
        }

        List<Payment> existingPayments = paymentRepository.findByOrderIdForUpdate(order.getId());
        for (Payment existing : existingPayments) {
            if (existing.getStatus() == PaymentStatus.SUCCEEDED) {
                throw new PaymentProcessingConflictException("Order already has a successful payment");
            }
        }
        for (Payment existing : existingPayments) {
            if (existing.getStatus() == PaymentStatus.PENDING) {
                return new PaymentInitiationOutcome(paymentMapper.toResponse(existing), HttpStatus.OK);
            }
        }

        PaymentInitiationResult providerInit = paymentProvider.initiatePayment(order);
        Payment payment = new Payment(
                order,
                providerInit.provider(),
                providerInit.providerPaymentId(),
                order.getTotal(),
                order.getCurrency(),
                PaymentStatus.PENDING
        );
        Payment saved = paymentRepository.saveAndFlush(payment);
        return new PaymentInitiationOutcome(paymentMapper.toResponse(saved), HttpStatus.CREATED);
    }

    @Transactional(readOnly = true)
    public PaymentResponse getLatestPaymentForOrder(UUID orderId, UserPrincipal principal) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        verifyOrderReadAccess(order, principal);

        Payment payment = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order"));
        return paymentMapper.toResponse(payment);
    }

    private void verifyOrderReadAccess(Order order, UserPrincipal principal) {
        Role role = principal.getRole();
        if (role == Role.ADMIN) {
            return;
        }
        if (role == Role.CUSTOMER) {
            UUID customerId = customerRepository.findByUserId(principal.getId())
                    .map(c -> c.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
            if (!order.getCustomer().getId().equals(customerId)) {
                throw new ResourceNotFoundException("Order not found");
            }
            return;
        }
        if (role == Role.RESTAURANT) {
            UUID restaurantId = restaurantRepository.findByUserId(principal.getId())
                    .map(r -> r.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
            if (!order.getRestaurant().getId().equals(restaurantId)) {
                throw new ResourceNotFoundException("Order not found");
            }
            return;
        }
        throw new ResourceNotFoundException("Order not found");
    }

    public record PaymentInitiationOutcome(PaymentResponse payment, HttpStatus httpStatus) {
    }
}
