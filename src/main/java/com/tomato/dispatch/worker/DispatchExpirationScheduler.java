package com.tomato.dispatch.worker;

import com.tomato.dispatch.service.DispatchExpirationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        name = "tomato.dispatch.worker-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class DispatchExpirationScheduler {

    private static final Logger log = LoggerFactory.getLogger(DispatchExpirationScheduler.class);

    private final DispatchExpirationService expirationService;

    public DispatchExpirationScheduler(DispatchExpirationService expirationService) {
        this.expirationService = expirationService;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.expiration-check-interval-ms:2000}")
    public void sweepExpiredOffers() {
        try {
            expirationService.expireDueOffers();
        } catch (RuntimeException ex) {
            log.warn("Error in dispatch expiration scheduler: {}", ex.getMessage());
        }
    }
}
