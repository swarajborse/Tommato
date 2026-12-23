package com.tomato.order.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.entity.Order;
import com.tomato.order.entity.OrderIdempotency;
import com.tomato.order.entity.OrderItem;
import com.tomato.order.entity.OrderStatusHistory;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.exception.IdempotencyConflictException;
import com.tomato.order.mapper.OrderMapper;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderCreationTxService {

    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository orderStatusHistoryRepository;
    private final OrderIdempotencyRepository orderIdempotencyRepository;
    private final OrderMapper orderMapper;

    public OrderCreationTxService(
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            OrderRepository orderRepository,
            OrderStatusHistoryRepository orderStatusHistoryRepository,
            OrderIdempotencyRepository orderIdempotencyRepository,
            OrderMapper orderMapper
    ) {
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.orderRepository = orderRepository;
        this.orderStatusHistoryRepository = orderStatusHistoryRepository;
        this.orderIdempotencyRepository = orderIdempotencyRepository;
        this.orderMapper = orderMapper;
    }

    @Transactional(readOnly = true)
    public UUID resolveCustomerIdByUserId(UUID userId) {
        return customerRepository.findByUserId(userId)
                .map(Customer::getId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer profile not found"));
    }

    @Transactional(readOnly = true)
    public Optional<OrderService.OrderCreationResult> findExistingIdempotentResult(
            UUID customerId,
            String idempotencyKey,
            String requestHash
    ) {
        Optional<OrderIdempotency> recordOpt = orderIdempotencyRepository
                .findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (recordOpt.isEmpty()) {
            return Optional.empty();
        }

        OrderIdempotency record = recordOpt.get();
        if (!record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key has already been used with a different request payload"
            );
        }

        Order existingOrder = orderRepository.findWithItemsById(record.getOrderId())
                .orElseThrow(() -> new IllegalStateException("Idempotency record points to missing order"));
        return Optional.of(new OrderService.OrderCreationResult(
                orderMapper.toOrderResponse(existingOrder),
                HttpStatus.valueOf(record.getResponseStatus())
        ));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OrderService.OrderCreationResult createOrderAtomically(
            UUID customerId,
            UUID actorUserId,
            String idempotencyKey,
            String requestHash,
            CreateOrderRequest request,
            OrderPricingService.PricingSummary pricing
    ) {
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer profile not found"));

        Restaurant restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("Restaurant not found"));
        if (!restaurant.isActive()) {
            throw new BadRequestException("Restaurant is currently inactive and cannot accept orders");
        }

        Order order = new Order(
                customer,
                restaurant,
                OrderStatus.PLACED,
                pricing.total(),
                pricing.currency(),
                request.deliveryAddress().trim(),
                request.deliveryLatitude(),
                request.deliveryLongitude(),
                idempotencyKey
        );
        for (OrderPricingService.PricedItem item : pricing.items()) {
            order.addItem(new OrderItem(item.itemName(), item.quantity(), item.unitPrice(), item.subtotal()));
        }

        Order savedOrder = orderRepository.saveAndFlush(order);

        orderStatusHistoryRepository.save(
                new OrderStatusHistory(savedOrder, null, OrderStatus.PLACED, actorUserId, "Order placed")
        );

        int responseStatus = HttpStatus.CREATED.value();
        orderIdempotencyRepository.saveAndFlush(
                new OrderIdempotency(customerId, idempotencyKey, requestHash, savedOrder.getId(), responseStatus)
        );

        OrderResponse response = orderMapper.toOrderResponse(savedOrder);
        return new OrderService.OrderCreationResult(response, HttpStatus.CREATED);
    }
}
