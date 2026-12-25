package com.tomato.support.tool;

import com.tomato.order.enums.PaymentEligibilityStatus;
import com.tomato.order.service.OrderPaymentEligibilityChecker;
import com.tomato.order.service.OrderService;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.support.dto.OrderLookupResult;
import com.tomato.support.metrics.SupportMetrics;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class OrderLookupTool {

    public static final String TOOL_NAME = "order_lookup";

    private final OrderService orderService;
    private final OrderPaymentEligibilityChecker paymentEligibilityChecker;
    private final SupportMetrics metrics;

    public OrderLookupTool(
            OrderService orderService,
            OrderPaymentEligibilityChecker paymentEligibilityChecker,
            SupportMetrics metrics
    ) {
        this.orderService = orderService;
        this.paymentEligibilityChecker = paymentEligibilityChecker;
        this.metrics = metrics;
    }

    public OrderLookupResult execute(UUID authorizedOrderId, UserPrincipal principal) {
        if (authorizedOrderId == null || principal == null) {
            throw new IllegalArgumentException("Authorized order ID and caller principal are required");
        }
        metrics.recordToolCall(TOOL_NAME);
        OrderService.OrderSupportSnapshot snapshot =
                orderService.getAuthorizedOrderSupportSnapshot(authorizedOrderId, principal);
        PaymentEligibilityStatus paymentStatus =
                paymentEligibilityChecker.checkAcceptanceEligibility(authorizedOrderId);

        return new OrderLookupResult(
                snapshot.orderId(),
                snapshot.status(),
                snapshot.createdAt(),
                snapshot.updatedAt(),
                paymentStatus,
                snapshot.assignedRiderId(),
                snapshot.assignedAt(),
                snapshot.restaurantLatitude(),
                snapshot.restaurantLongitude(),
                snapshot.deliveryLatitude(),
                snapshot.deliveryLongitude(),
                snapshot.total(),
                snapshot.currency()
        );
    }
}
