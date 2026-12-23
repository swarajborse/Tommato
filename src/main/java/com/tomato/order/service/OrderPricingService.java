package com.tomato.order.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Computes order line-item subtotals and server-authoritative totals using BigDecimal.
 *
 * <p>Note for Phase 2: submitted item names and unit prices are provisional client-supplied snapshots
 * because restaurant menu/catalogue integration is out of scope for Phase 2. Production ordering
 * must validate item existence and prices against a trusted restaurant catalogue prior to payment.
 */
@Service
public class OrderPricingService {

    public static final String DEFAULT_CURRENCY = "INR";
    private static final int MAX_ITEMS = 50;
    private static final int MAX_ITEM_QUANTITY = 20;

    public PricingSummary calculatePricing(CreateOrderRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw new BadRequestException("Order must contain at least one item");
        }
        if (request.items().size() > MAX_ITEMS) {
            throw new BadRequestException("Order cannot contain more than " + MAX_ITEMS + " line items");
        }
        validateCoordinates(request.deliveryLatitude(), request.deliveryLongitude());

        String normalizedCurrency = normalizeAndValidateCurrency(request.currency());

        List<PricedItem> pricedItems = new ArrayList<>(request.items().size());
        BigDecimal total = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        for (CreateOrderItemRequest item : request.items()) {
            PricedItem pricedItem = priceLineItem(item);
            pricedItems.add(pricedItem);
            total = total.add(pricedItem.subtotal());
        }

        if (total.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Order total must be positive");
        }

        return new PricingSummary(normalizedCurrency, total.setScale(2, RoundingMode.HALF_UP), List.copyOf(pricedItems));
    }

    private PricedItem priceLineItem(CreateOrderItemRequest item) {
        if (item == null || !StringUtils.hasText(item.itemName())) {
            throw new BadRequestException("Item name must not be blank");
        }
        if (item.quantity() == null || item.quantity() < 1 || item.quantity() > MAX_ITEM_QUANTITY) {
            throw new BadRequestException("Item quantity must be between 1 and " + MAX_ITEM_QUANTITY);
        }
        if (item.unitPrice() == null || item.unitPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Unit price must be greater than 0");
        }

        BigDecimal unitPrice = item.unitPrice().setScale(2, RoundingMode.HALF_UP);
        BigDecimal subtotal = unitPrice
                .multiply(BigDecimal.valueOf(item.quantity()))
                .setScale(2, RoundingMode.HALF_UP);

        return new PricedItem(item.itemName().trim(), item.quantity(), unitPrice, subtotal);
    }

    private void validateCoordinates(Double latitude, Double longitude) {
        if (latitude == null || longitude == null
                || !Double.isFinite(latitude) || !Double.isFinite(longitude)) {
            throw new BadRequestException("Delivery coordinates must be finite numbers");
        }
        if (latitude < -90.0 || latitude > 90.0) {
            throw new BadRequestException("Delivery latitude must be between -90.0 and 90.0");
        }
        if (longitude < -180.0 || longitude > 180.0) {
            throw new BadRequestException("Delivery longitude must be between -180.0 and 180.0");
        }
    }

    private String normalizeAndValidateCurrency(String currency) {
        if (!StringUtils.hasText(currency)) {
            return DEFAULT_CURRENCY;
        }
        String normalized = currency.trim().toUpperCase(Locale.ROOT);
        try {
            Currency.getInstance(normalized);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Unsupported currency code: " + normalized);
        }
        return normalized;
    }

    public record PricedItem(
            String itemName,
            int quantity,
            BigDecimal unitPrice,
            BigDecimal subtotal
    ) {
    }

    public record PricingSummary(
            String currency,
            BigDecimal total,
            List<PricedItem> items
    ) {
    }
}
