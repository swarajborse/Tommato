package com.tomato.rider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ForbiddenOperationException;
import com.tomato.rider.dto.RiderLocationUpdateRequest;
import com.tomato.rider.dto.RiderLocationUpdateResponse;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class RiderLocationServiceTest {

    private static final Instant FIXED_SERVER_NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final RiderRepository riderRepository = mock(RiderRepository.class);
    private final RiderLocationStore locationStore = mock(RiderLocationStore.class);
    private final TransactionTemplate transactionTemplate = immediateTransactionTemplate();
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final RiderLocationService locationService = new RiderLocationService(
            riderRepository,
            locationStore,
            Clock.fixed(FIXED_SERVER_NOW, ZoneOffset.UTC),
            transactionTemplate,
            eventPublisher
    );

    @Test
    void shouldUpdateLocationUsingServerReceiveTimestampNotClientTimestamp() {
        Rider rider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, true);
        UserPrincipal principal = UserPrincipal.from(rider.getUser());
        Instant staleClientTs = Instant.parse("2026-12-24T10:00:00Z");

        when(riderRepository.findWithUserByUserId(principal.getId())).thenReturn(Optional.of(rider));

        RiderLocationUpdateResponse response = locationService.updateRiderLocation(
                rider.getId(),
                new RiderLocationUpdateRequest(19.8762, 75.3433, 8.5, staleClientTs),
                principal
        );

        assertThat(response.riderId()).isEqualTo(rider.getId());
        assertThat(response.status()).isEqualTo(RiderAvailabilityStatus.AVAILABLE);
        assertThat(response.locationUpdated()).isTrue();
        assertThat(response.lastSeen()).isEqualTo(FIXED_SERVER_NOW);

        verify(locationStore).upsertLocation(
                rider.getId(), 19.8762, 75.3433, FIXED_SERVER_NOW, RiderAvailabilityStatus.AVAILABLE
        );
        verify(riderRepository).syncOnlineTransition(
                rider.getId(), RiderAvailabilityStatus.AVAILABLE, FIXED_SERVER_NOW
        );
    }

    @Test
    void shouldRejectInvalidCoordinatesBeforeQueryingDatabaseOrStore() {
        UUID riderId = UUID.randomUUID();
        User user = new User("Rider", "r@example.com", "hash", Role.RIDER, "9876543210");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        UserPrincipal principal = UserPrincipal.from(user);

        assertThatThrownBy(() -> locationService.updateRiderLocation(
                riderId, new RiderLocationUpdateRequest(91.0, 75.34, 5.0, null), principal
        )).isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> locationService.updateRiderLocation(
                riderId, new RiderLocationUpdateRequest(19.87, -181.0, 5.0, null), principal
        )).isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> locationService.updateRiderLocation(
                riderId, new RiderLocationUpdateRequest(Double.NaN, 75.34, 5.0, null), principal
        )).isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> locationService.updateRiderLocation(
                riderId, new RiderLocationUpdateRequest(19.87, 75.34, -2.0, null), principal
        )).isInstanceOf(BadRequestException.class);

        verify(locationStore, never()).upsertLocation(any(), anyDouble(), anyDouble(), any(), any());
    }

    @Test
    void shouldRejectRiderSpoofingAnotherRiderIdAndInactiveRiders() {
        Rider ownRider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 1, true, true);
        UUID otherRiderId = UUID.randomUUID();
        when(riderRepository.findWithUserByUserId(ownRider.getUser().getId())).thenReturn(Optional.of(ownRider));

        assertThatThrownBy(() -> locationService.updateRiderLocation(
                otherRiderId,
                new RiderLocationUpdateRequest(19.8762, 75.3433, null, null),
                UserPrincipal.from(ownRider.getUser())
        )).isInstanceOf(ForbiddenOperationException.class);

        Rider inactiveRider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 1, false, true);
        when(riderRepository.findWithUserByUserId(inactiveRider.getUser().getId())).thenReturn(Optional.of(inactiveRider));

        assertThatThrownBy(() -> locationService.updateRiderLocation(
                inactiveRider.getId(),
                new RiderLocationUpdateRequest(19.8762, 75.3433, null, null),
                UserPrincipal.from(inactiveRider.getUser())
        )).isInstanceOf(ForbiddenOperationException.class);

        verify(locationStore, never()).upsertLocation(any(), anyDouble(), anyDouble(), any(), any());
    }

    @Test
    void shouldNotBecomeAvailableWhenOperationallyUnavailableOrAtFullCapacity() {
        Rider unavailableRider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, false);
        when(riderRepository.findWithUserByUserId(unavailableRider.getUser().getId())).thenReturn(Optional.of(unavailableRider));

        RiderLocationUpdateResponse unavailableResp = locationService.updateRiderLocation(
                unavailableRider.getId(),
                new RiderLocationUpdateRequest(19.8762, 75.3433, null, null),
                UserPrincipal.from(unavailableRider.getUser())
        );
        assertThat(unavailableResp.status()).isEqualTo(RiderAvailabilityStatus.OFFLINE);
        assertThat(unavailableResp.locationUpdated()).isTrue();

        Rider fullRider = buildRider(UUID.randomUUID(), UUID.randomUUID(), 2, true, true);
        fullRider.setAssignedOrderCount(2);
        when(riderRepository.findWithUserByUserId(fullRider.getUser().getId())).thenReturn(Optional.of(fullRider));

        RiderLocationUpdateResponse busyResp = locationService.updateRiderLocation(
                fullRider.getId(),
                new RiderLocationUpdateRequest(19.8762, 75.3433, null, null),
                UserPrincipal.from(fullRider.getUser())
        );
        assertThat(busyResp.status()).isEqualTo(RiderAvailabilityStatus.BUSY);
    }

    private Rider buildRider(UUID riderId, UUID userId, int capacity, boolean active, boolean operationallyAvailable) {
        User user = new User("Rider", userId + "@example.com", "hash", Role.RIDER, "9876543210");
        user.setActive(true);
        ReflectionTestUtils.setField(user, "id", userId);
        Rider rider = new Rider(user, capacity);
        rider.setActive(active);
        rider.setOperationallyAvailable(operationallyAvailable);
        ReflectionTestUtils.setField(rider, "id", riderId);
        return rider;
    }

    private static TransactionTemplate immediateTransactionTemplate() {
        return new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(mock(TransactionStatus.class));
            }
        };
    }
}
