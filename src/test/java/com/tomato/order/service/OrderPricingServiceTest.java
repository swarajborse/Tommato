package com.tomato.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.common.exception.BadRequestException;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderPricingServiceTest {

    private final OrderPricingService pricingService = new OrderPricingService();

    @Test
    void shouldCalculateExactBigDecimalSubtotalsAndTotal() {
        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(),
                List.of(
                        new CreateOrderItemRequest("Paneer Pizza", 2, new BigDecimal("250.00")),
                        new CreateOrderItemRequest("Cold Coffee", 1, new BigDecimal("100.00"))
                ),
                "123 MG Road, Pune",
                19.8762,
                75.3433,
                null
        );

        OrderPricingService.PricingSummary summary = pricingService.calculatePricing(request);

        assertThat(summary.currency()).isEqualTo("INR");
        assertThat(summary.total()).isEqualByComparingTo("600.00");
        assertThat(summary.items()).hasSize(2);
        assertThat(summary.items().get(0).subtotal()).isEqualByComparingTo("500.00");
        assertThat(summary.items().get(1).subtotal()).isEqualByComparingTo("100.00");
    }

    @Test
    void shouldRejectInvalidCurrencyAndBoundsAndNonFiniteCoordinates() {
        CreateOrderRequest badCurrency = new CreateOrderRequest(
                UUID.randomUUID(),
                List.of(new CreateOrderItemRequest("Pizza", 1, new BigDecimal("199.99"))),
                "Sample Address",
                18.5,
                73.8,
                "XYZ"
        );
        assertThatThrownBy(() -> pricingService.calculatePricing(badCurrency))
                .isInstanceOf(BadRequestException.class);

        CreateOrderRequest nonFiniteLat = new CreateOrderRequest(
                UUID.randomUUID(),
                List.of(new CreateOrderItemRequest("Pizza", 1, new BigDecimal("199.99"))),
                "Sample Address",
                Double.NaN,
                73.8,
                "INR"
        );
        assertThatThrownBy(() -> pricingService.calculatePricing(nonFiniteLat))
                .isInstanceOf(BadRequestException.class);

        CreateOrderRequest tooManyItems = new CreateOrderRequest(
                UUID.randomUUID(),
                Collections.nCopies(51, new CreateOrderItemRequest("Item", 1, new BigDecimal("10.00"))),
                "Sample Address",
                18.5,
                73.8,
                "INR"
        );
        assertThatThrownBy(() -> pricingService.calculatePricing(tooManyItems))
                .isInstanceOf(BadRequestException.class);
    }
}
