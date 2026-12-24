package com.tomato.rider.service;

import com.tomato.rider.dto.RiderEligibilityResult;
import java.util.UUID;

/**
 * Phase 4 dispatch eligibility boundary consumed by the future Phase 5 dispatch engine.
 */
public interface RiderDispatchEligibilityService {

    boolean isEligibleForDispatch(UUID riderId);

    RiderEligibilityResult checkDispatchEligibility(UUID riderId);
}
