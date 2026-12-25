package com.tomato.order.service;

import com.tomato.common.event.OrderStatusChangedEvent;
import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.dto.UpdateOrderStatusRequest;
import com.tomato.order.entity.Order;
import com.tomato.order.entity.OrderStatusHistory;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.exception.InvalidOrderStateTransitionException;
import com.tomato.order.exception.OrderAcceptanceNotAllowedException;
import com.tomato.order.mapper.OrderMapper;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.enums.Role;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class OrderStatusService {

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository orderStatusHistoryRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final OrderStateMachine orderStateMachine;
    private final OrderPaymentEligibilityChecker paymentEligibilityChecker;
    private final OrderPolicyProperties orderPolicyProperties;
    private final OrderDispatchHook orderDispatchHook;
    private final OrderMapper orderMapper;
    private final ApplicationEventPublisher eventPublisher;

    public OrderStatusService(
            OrderRepository orderRepository,
            OrderStatusHistoryRepository orderStatusHistoryRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            OrderStateMachine orderStateMachine,
            OrderPaymentEligibilityChecker paymentEligibilityChecker,
            OrderPolicyProperties orderPolicyProperties,
            OrderDispatchHook orderDispatchHook,
            OrderMapper orderMapper,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.orderStatusHistoryRepository = orderStatusHistoryRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.orderStateMachine = orderStateMachine;
        this.paymentEligibilityChecker = paymentEligibilityChecker;
        this.orderPolicyProperties = orderPolicyProperties;
        this.orderDispatchHook = orderDispatchHook;
        this.orderMapper = orderMapper;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public OrderResponse transitionStatus(
            UUID orderId,
            UpdateOrderStatusRequest request,
            UserPrincipal principal
    ) {
        Role callerRole = principal.getRole();

        // Acquire PostgreSQL row-level write lock (SELECT ... FOR UPDATE) on orders row
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));

        OrderStatus targetStatus = request.status();
        verifyCallerOwnershipAndRolePermission(order, principal, targetStatus, request.reason());

        OrderStatus currentStatus = order.getStatus();
        orderStateMachine.validateTransition(currentStatus, targetStatus);

        verifyBusinessConditions(order, currentStatus, targetStatus, callerRole);

        order.setStatus(targetStatus);
        Order savedOrder = orderRepository.saveAndFlush(order);

        String normalizedReason = StringUtils.hasText(request.reason())
                ? request.reason().trim()
                : defaultReasonFor(targetStatus);
        orderStatusHistoryRepository.save(
                new OrderStatusHistory(savedOrder, currentStatus, targetStatus, principal.getId(), normalizedReason)
        );

        if (targetStatus == OrderStatus.READY) {
            orderDispatchHook.onOrderReady(savedOrder);
        } else if (targetStatus == OrderStatus.CANCELLED) {
            orderDispatchHook.onOrderCancelled(savedOrder, normalizedReason);
        } else if (targetStatus == OrderStatus.DELIVERED) {
            orderDispatchHook.onOrderDelivered(savedOrder);
        }

        // Initialize items inside transaction before mapping DTO
        savedOrder.getItems().size();
        OrderResponse response = orderMapper.toOrderResponse(savedOrder);
        eventPublisher.publishEvent(new OrderStatusChangedEvent(
                savedOrder.getId(),
                currentStatus,
                targetStatus,
                savedOrder.getAssignedRider() != null ? savedOrder.getAssignedRider().getId() : null,
                savedOrder.getRestaurant().getLatitude(),
                savedOrder.getRestaurant().getLongitude(),
                savedOrder.getDeliveryLatitude(),
                savedOrder.getDeliveryLongitude(),
                normalizedReason,
                Instant.now()
        ));
        return response;
    }

    private void verifyCallerOwnershipAndRolePermission(
            Order order,
            UserPrincipal principal,
            OrderStatus targetStatus,
            String reason
    ) {
        Role role = principal.getRole();
        switch (role) {
            case CUSTOMER -> {
                UUID customerId = customerRepository.findByUserId(principal.getId())
                        .map(c -> c.getId())
                        .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
                if (!order.getCustomer().getId().equals(customerId)) {
                    throw new ResourceNotFoundException("Order not found");
                }
                if (targetStatus != OrderStatus.CANCELLED) {
                    throw new ForbiddenOperationException("Customers may only request order cancellation");
                }
            }
            case RESTAURANT -> {
                UUID restaurantId = restaurantRepository.findByUserId(principal.getId())
                        .map(r -> r.getId())
                        .orElseThrow(() -> new ResourceNotFoundException("Order not found"));
                if (!order.getRestaurant().getId().equals(restaurantId)) {
                    throw new ResourceNotFoundException("Order not found");
                }
                if (targetStatus != OrderStatus.ACCEPTED && targetStatus != OrderStatus.READY) {
                    throw new ForbiddenOperationException(
                            "Restaurants may only transition orders to ACCEPTED or READY"
                    );
                }
            }
            case ADMIN -> {
                if (!StringUtils.hasText(reason)) {
                    throw new BadRequestException("Administrative status transitions require an audit reason");
                }
            }
            case RIDER -> {
                Rider callerRider = riderRepository.findByUserId(principal.getId())
                        .orElseThrow(() -> new ForbiddenOperationException("Rider profile not found"));
                if (order.getAssignedRider() == null
                        || !order.getAssignedRider().getId().equals(callerRider.getId())) {
                    throw new ForbiddenOperationException(
                            "Only the assigned rider may transition pickup or delivery status for this order"
                    );
                }
                if (targetStatus != OrderStatus.PICKED_UP && targetStatus != OrderStatus.DELIVERED) {
                    throw new ForbiddenOperationException(
                            "Riders may only transition assigned orders to PICKED_UP or DELIVERED"
                    );
                }
            }
        }
    }

    private void verifyBusinessConditions(
            Order order,
            OrderStatus currentStatus,
            OrderStatus targetStatus,
            Role callerRole
    ) {
        if (targetStatus == OrderStatus.ACCEPTED) {
            PaymentEligibilityStatus eligibility = paymentEligibilityChecker.checkAcceptanceEligibility(order.getId());
            if (!eligibility.isEligibleForAcceptance()) {
                throw new OrderAcceptanceNotAllowedException(
                        "Order cannot be accepted before successful payment (payment status: " + eligibility + ")"
                );
            }
        }

        if (targetStatus == OrderStatus.PICKED_UP || targetStatus == OrderStatus.DELIVERED) {
            if (order.getAssignedRider() == null) {
                throw new InvalidOrderStateTransitionException(
                        "Transition to " + targetStatus + " requires an assigned rider"
                );
            }
        }

        if (targetStatus == OrderStatus.CANCELLED) {
            if (currentStatus == OrderStatus.ACCEPTED
                    && callerRole == Role.CUSTOMER
                    && !orderPolicyProperties.allowCustomerCancelAfterAccept()) {
                throw new InvalidOrderStateTransitionException(
                        "Cancellation policy prohibits customer cancellation after acceptance"
                );
            }
            if (currentStatus == OrderStatus.READY) {
                if (callerRole == Role.CUSTOMER && !orderPolicyProperties.allowCustomerCancelWhenReady()) {
                    throw new InvalidOrderStateTransitionException(
                            "Order is already READY and cannot be cancelled by customer"
                    );
                }
                if (callerRole == Role.ADMIN && !orderPolicyProperties.allowAdminCancelWhenReadyBeforeDispatch()) {
                    throw new InvalidOrderStateTransitionException(
                            "Cancellation policy prohibits cancellation once order is READY"
                    );
                }
            }
        }
    }

    private String defaultReasonFor(OrderStatus targetStatus) {
        return "Order transitioned to " + targetStatus.name();
    }
}
