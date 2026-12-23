package com.tomato.order.service;

import com.tomato.order.dto.CreateOrderRequest;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.stereotype.Service;

@Service
public class OrderRequestHashService {

    public String computeHash(CreateOrderRequest request, OrderPricingService.PricingSummary pricing) {
        StringBuilder canonical = new StringBuilder();
        appendToken(canonical, request.restaurantId().toString());
        appendToken(canonical, pricing.currency());
        appendToken(canonical, request.deliveryAddress().trim());
        appendToken(canonical, BigDecimal.valueOf(request.deliveryLatitude()).stripTrailingZeros().toPlainString());
        appendToken(canonical, BigDecimal.valueOf(request.deliveryLongitude()).stripTrailingZeros().toPlainString());
        appendToken(canonical, Integer.toString(pricing.items().size()));
        for (OrderPricingService.PricedItem item : pricing.items()) {
            appendToken(canonical, item.itemName());
            appendToken(canonical, Integer.toString(item.quantity()));
            appendToken(canonical, item.unitPrice().toPlainString());
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private void appendToken(StringBuilder sb, String value) {
        sb.append(value.length()).append(':').append(value).append('|');
    }
}
