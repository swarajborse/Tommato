package com.tomato.order.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.dto.OrderStatusHistoryResponse;
import com.tomato.order.entity.Order;
import com.tomato.order.mapper.OrderMapper;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.enums.Role;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class OrderService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final OrderPricingService orderPricingService;
    private final OrderRequestHashService orderRequestHashService;
    private final OrderCreationTxService orderCreationTxService;
    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository orderStatusHistoryRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final OrderMapper orderMapper;

    public OrderService(
            OrderPricingService orderPricingService,
            OrderRequestHashService orderRequestHashService,
            OrderCreationTxService orderCreationTxService,
            OrderRepository orderRepository,
            OrderStatusHistoryRepository orderStatusHistoryRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            OrderMapper orderMapper
    ) {
        this.orderPricingService = orderPricingService;
        this.orderRequestHashService = orderRequestHashService;
        this.orderCreationTxService = orderCreationTxService;
        this.orderRepository = orderRepository;
        this.orderStatusHistoryRepository = orderStatusHistoryRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.orderMapper = orderMapper;
    }

    public OrderCreationResult createOrder(
            String idempotencyKey,
            CreateOrderRequest request,
            UserPrincipal principal
    ) {
        String normalizedKey = validateAndNormalizeIdempotencyKey(idempotencyKey);
        OrderPricingService.PricingSummary pricing = orderPricingService.calculatePricing(request);
        String requestHash = orderRequestHashService.computeHash(request, pricing);

        UUID customerId = orderCreationTxService.resolveCustomerIdByUserId(principal.getId());

        Optional<OrderCreationResult> existing = orderCreationTxService
                .findExistingIdempotentResult(customerId, normalizedKey, requestHash);
        if (existing.isPresent()) {
            return existing.get();
        }

        try {
            return orderCreationTxService.createOrderAtomically(
                    customerId,
                    principal.getId(),
                    normalizedKey,
                    requestHash,
                    request,
                    pricing
            );
        } catch (DataIntegrityViolationException ex) {
            return orderCreationTxService.findExistingIdempotentResult(customerId, normalizedKey, requestHash)
                    .orElseThrow(() -> ex);
        }
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderById(UUID orderId, UserPrincipal principal) {
        Order order = orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        verifyReadAccess(order, principal);
        return orderMapper.toOrderResponse(order);
    }

    /**
     * Read-only support/tracking snapshot enforcing ownership checks without exposing customer PII.
     */
    @Transactional(readOnly = true)
    public OrderSupportSnapshot getAuthorizedOrderSupportSnapshot(UUID orderId, UserPrincipal principal) {
        Order order = orderRepository.findWithTrackingAssociationsById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        verifyReadAccess(order, principal);
        return new OrderSupportSnapshot(
                order.getId(),
                order.getStatus(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                order.getTotal(),
                order.getCurrency(),
                order.getAssignedRider() != null ? order.getAssignedRider().getId() : null,
                order.getAssignedAt(),
                order.getRestaurant().getLatitude(),
                order.getRestaurant().getLongitude(),
                order.getDeliveryLatitude(),
                order.getDeliveryLongitude()
        );
    }

    @Transactional(readOnly = true)
    public List<OrderStatusHistoryResponse> getOrderHistory(UUID orderId, UserPrincipal principal) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        verifyReadAccess(order, principal);
        return orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
                .map(orderMapper::toHistoryResponse)
                .toList();
    }

    private void verifyReadAccess(Order order, UserPrincipal principal) {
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
        if (role == Role.RIDER) {
            UUID riderId = riderRepository.findByUserId(principal.getId())
                    .map(r -> r.getId())
                    .orElseThrow(() -> new ForbiddenOperationException("Rider profile not found"));
            if (order.getAssignedRider() != null && order.getAssignedRider().getId().equals(riderId)) {
                return;
            }
            throw new ForbiddenOperationException("Riders may only view orders assigned to them");
        }
        throw new ResourceNotFoundException("Order not found");
    }

    private String validateAndNormalizeIdempotencyKey(String idempotencyKey) {
        if (!StringUtils.hasText(idempotencyKey)) {
            throw new BadRequestException("Idempotency-Key header is required");
        }
        String trimmed = idempotencyKey.trim();
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new BadRequestException(
                    "Idempotency-Key must not exceed " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }
        return trimmed;
    }

    public record OrderCreationResult(OrderResponse order, HttpStatus httpStatus) {
    }

    public record OrderSupportSnapshot(
            UUID orderId,
            com.tomato.order.enums.OrderStatus status,
            java.time.Instant createdAt,
            java.time.Instant updatedAt,
            java.math.BigDecimal total,
            String currency,
            UUID assignedRiderId,
            java.time.Instant assignedAt,
            Double restaurantLatitude,
            Double restaurantLongitude,
            Double deliveryLatitude,
            Double deliveryLongitude
    ) {
    }
}
