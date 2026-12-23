package com.tomato.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.order.enums.OrderStatus;
import com.tomato.order.exception.InvalidOrderStateTransitionException;
import org.junit.jupiter.api.Test;

class OrderStateMachineTest {

    private final OrderStateMachine stateMachine = new OrderStateMachine();

    @Test
    void shouldAllowAllValidLifecycleAndCancellationTransitions() {
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.PLACED, OrderStatus.ACCEPTED))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.PLACED, OrderStatus.CANCELLED))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.ACCEPTED, OrderStatus.READY))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.ACCEPTED, OrderStatus.CANCELLED))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.READY, OrderStatus.PICKED_UP))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.READY, OrderStatus.CANCELLED))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(OrderStatus.PICKED_UP, OrderStatus.DELIVERED))
                .doesNotThrowAnyException();
    }

    @Test
    void shouldRejectAllIllegalAndTerminalTransitions() {
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.PLACED, OrderStatus.DELIVERED)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.PLACED, OrderStatus.READY)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.READY, OrderStatus.PLACED)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.DELIVERED, OrderStatus.ACCEPTED)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.DELIVERED, OrderStatus.CANCELLED)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.CANCELLED, OrderStatus.ACCEPTED)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.PICKED_UP, OrderStatus.CANCELLED)).isFalse();
        assertThat(stateMachine.isTransitionAllowed(OrderStatus.PLACED, OrderStatus.PLACED)).isFalse();

        assertThatThrownBy(() -> stateMachine.validateTransition(OrderStatus.PLACED, OrderStatus.READY))
                .isInstanceOf(InvalidOrderStateTransitionException.class);
        assertThatThrownBy(() -> stateMachine.validateTransition(OrderStatus.CANCELLED, OrderStatus.ACCEPTED))
                .isInstanceOf(InvalidOrderStateTransitionException.class);
    }
}
