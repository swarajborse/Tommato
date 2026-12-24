package com.tomato.dispatch.dto;

import java.util.UUID;

public record OrderReadyOutboxSignal(UUID outboxEventId, UUID orderId) {
}
