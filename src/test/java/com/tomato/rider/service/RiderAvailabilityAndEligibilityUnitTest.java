package com.tomato.rider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.BadRequestException;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.dto.RiderEligibilityResult;
import com.tomato.rider.dto.RiderProfileResponse;
import com.tomato.rider.dto.UpdateRiderAvailabilityRequest;
import com.tomato.rider.dto.UpdateRiderCapacityRequest;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class RiderAvailabilityAndEligibilityUnitTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final RiderRepository riderRepository = mock(RiderRepository.class);
    private final RiderLocationStore locationStore = mock(RiderLocationStore.class);
    private final RiderLocationProperties properties = new RiderLocationProperties(
            60L, 60L, 5.0, 10000L, "tomato:riders:geo", "tomato:riders:last_seen", "tomato:riders:availability"
    );
    private final Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final RiderService riderService = new RiderService(riderRepository, locationStore, properties, clock);
    private final DefaultRiderDispatchEligibilityService eligibilityService =
            new DefaultRiderDispatchEligibilityService(riderRepository, locationStore, properties, clock);

    @Test
    void shouldKeepNewRiderOfflineWhenSettingAvailableWithoutFreshHeartbeat() {
        Rider rider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, true, true);
        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));
        when(locationStore.getLastSeen(rider.getId())).thenReturn(Optional.empty());
        when(riderRepository.saveAndFlush(any(Rider.class))).thenAnswer(inv -> inv.getArgument(0));

        RiderProfileResponse response = riderService.updateOperationalAvailability(
                rider.getUser().getId(),
                new UpdateRiderAvailabilityRequest(RiderAvailabilityStatus.AVAILABLE)
        );

        assertThat(response.operationallyAvailable()).isTrue();
        assertThat(response.availabilityStatus()).isEqualTo(RiderAvailabilityStatus.OFFLINE);
        verify(locationStore, never()).updateAvailabilityOnly(any(), any());
    }

    @Test
    void shouldTransitionToAvailableWhenFreshHeartbeatExistsWithinMaxAge() {
        Rider rider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, true, false);
        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));
        when(locationStore.getLastSeen(rider.getId())).thenReturn(Optional.of(FIXED_NOW.minusSeconds(30)));
        when(riderRepository.saveAndFlush(any(Rider.class))).thenAnswer(inv -> inv.getArgument(0));

        RiderProfileResponse response = riderService.updateOperationalAvailability(
                rider.getUser().getId(),
                new UpdateRiderAvailabilityRequest(RiderAvailabilityStatus.AVAILABLE)
        );

        assertThat(response.operationallyAvailable()).isTrue();
        assertThat(response.availabilityStatus()).isEqualTo(RiderAvailabilityStatus.AVAILABLE);
        verify(locationStore).updateAvailabilityOnly(rider.getId(), RiderAvailabilityStatus.AVAILABLE);
    }

    @Test
    void shouldRejectCapacityLowerThanAssignedOrdersAndBusyToAvailableSwitch() {
        Rider rider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 3, true, true, true);
        rider.setAssignedOrderCount(2);
        when(riderRepository.findWithUserByUserId(rider.getUser().getId())).thenReturn(Optional.of(rider));

        assertThatThrownBy(() -> riderService.updateCapacity(
                rider.getUser().getId(), new UpdateRiderCapacityRequest(1)
        )).isInstanceOf(BadRequestException.class);

        Rider fullRider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, true, true);
        fullRider.setAssignedOrderCount(2);
        when(riderRepository.findWithUserByUserId(fullRider.getUser().getId())).thenReturn(Optional.of(fullRider));

        assertThatThrownBy(() -> riderService.updateOperationalAvailability(
                fullRider.getUser().getId(),
                new UpdateRiderAvailabilityRequest(RiderAvailabilityStatus.AVAILABLE)
        )).isInstanceOf(BadRequestException.class);
    }

    @Test
    void shouldEvaluateAllFiveDispatchEligibilityInvariants() {
        Rider rider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, true, true);
        rider.setAssignedOrderCount(1);
        rider.setAvailabilityStatus(RiderAvailabilityStatus.AVAILABLE);

        when(riderRepository.findWithUserById(rider.getId())).thenReturn(Optional.of(rider));
        when(locationStore.getLastSeen(rider.getId())).thenReturn(Optional.of(FIXED_NOW.minusSeconds(59)));
        when(locationStore.getAvailability(rider.getId())).thenReturn(Optional.of(RiderAvailabilityStatus.AVAILABLE));

        RiderEligibilityResult eligible = eligibilityService.checkDispatchEligibility(rider.getId());
        assertThat(eligible.eligible()).isTrue();
        assertThat(eligible.online()).isTrue();
        assertThat(eligible.remainingCapacity()).isEqualTo(1);

        // Heartbeat exactly at 60s threshold -> expired/OFFLINE
        when(locationStore.getLastSeen(rider.getId())).thenReturn(Optional.of(FIXED_NOW.minusSeconds(60)));
        RiderEligibilityResult expired = eligibilityService.checkDispatchEligibility(rider.getId());
        assertThat(expired.eligible()).isFalse();
        assertThat(expired.online()).isFalse();
        assertThat(expired.status()).isEqualTo(RiderAvailabilityStatus.OFFLINE);

        // Inactive rider -> ineligible even with fresh heartbeat
        rider.setActive(false);
        when(locationStore.getLastSeen(rider.getId())).thenReturn(Optional.of(FIXED_NOW));
        assertThat(eligibilityService.isEligibleForDispatch(rider.getId())).isFalse();
    }

    private Rider buildRider(
            UUID riderId,
            UUID userId,
            int capacity,
            boolean riderActive,
            boolean userActive,
            boolean operationallyAvailable
    ) {
        User user = new User("Rider", userId + "@example.com", "hash", Role.RIDER, "9876543210");
        user.setActive(userActive);
        ReflectionTestUtils.setField(user, "id", userId);
        Rider rider = new Rider(user, capacity);
        rider.setActive(riderActive);
        rider.setOperationallyAvailable(operationallyAvailable);
        ReflectionTestUtils.setField(rider, "id", riderId);
        return rider;
    }
}
