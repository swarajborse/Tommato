package com.tomato.order.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderRequestHashServiceTest {

    private final OrderPricingService pricingService = new OrderPricingService();
    private final OrderRequestHashService hashService = new OrderRequestHashService();

    @Test
    void shouldProduceIdenticalHashForEquivalentCanonicalPayloads() {
        UUID restaurantId = UUID.randomUUID();
        CreateOrderRequest req1 = new CreateOrderRequest(
                restaurantId,
                List.of(new CreateOrderItemRequest("Paneer Pizza", 2, new BigDecimal("250.0"))),
                "  Sample delivery address  ",
                19.87620,
                75.3433,
                null
        );
        CreateOrderRequest req2 = new CreateOrderRequest(
                restaurantId,
                List.of(new CreateOrderItemRequest("Paneer Pizza", 2, new BigDecimal("250.00"))),
                "Sample delivery address",
                19.8762,
                75.34330,
                "INR"
        );

        String hash1 = hashService.computeHash(req1, pricingService.calculatePricing(req1));
        String hash2 = hashService.computeHash(req2, pricingService.calculatePricing(req2));

        assertThat(hash1).hasSize(64).isEqualTo(hash2);
    }

    @Test
    void shouldProduceDifferentHashWhenPayloadDiffers() {
        UUID restaurantId = UUID.randomUUID();
        CreateOrderRequest req1 = new CreateOrderRequest(
                restaurantId,
                List.of(new CreateOrderItemRequest("Paneer Pizza", 2, new BigDecimal("250.00"))),
                "Sample delivery address",
                19.8762,
                75.3433,
                "INR"
        );
        CreateOrderRequest req2 = new CreateOrderRequest(
                restaurantId,
                List.of(new CreateOrderItemRequest("Paneer Pizza", 3, new BigDecimal("250.00"))),
                "Sample delivery address",
                19.8762,
                75.3433,
                "INR"
        );

        String hash1 = hashService.computeHash(req1, pricingService.calculatePricing(req1));
        String hash2 = hashService.computeHash(req2, pricingService.calculatePricing(req2));

        assertThat(hash1).isNotEqualTo(hash2);
    }
}
