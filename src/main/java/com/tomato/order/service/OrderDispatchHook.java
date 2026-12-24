package com.tomato.order.service;

import com.tomato.order.entity.Order;

/**
 * Decoupled lifecycle hook implemented by the dispatch module in Phase 5
 * without introducing circular dependencies back from com.tomato.order.
 */
public interface OrderDispatchHook {

    void onOrderReady(Order order);

    void onOrderCancelled(Order order, String reason);

    void onOrderDelivered(Order order);
}
