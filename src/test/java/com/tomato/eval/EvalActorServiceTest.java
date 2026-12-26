package com.tomato.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.eval.config.EvalProperties;
import com.tomato.eval.dto.EvalActorsRequest;
import com.tomato.eval.dto.EvalActorsResponse;
import com.tomato.eval.service.EvalActorService;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationStore;
import com.tomato.security.jwt.JwtService;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class EvalActorServiceTest {

    @Test
    void shouldRejectWhenDisabledOrExceedingBounds() {
        EvalActorService disabledService = buildService(new EvalProperties(false, 5, 5, 5));
        EvalActorsRequest validReq = new EvalActorsRequest(1, 1, 1, new EvalActorsRequest.Coordinates(19.8762, 75.3433), 2, "t1");
        assertThatThrownBy(() -> disabledService.createOrReuseActors(validReq))
                .isInstanceOf(ResourceNotFoundException.class);

        EvalActorService boundedService = buildService(new EvalProperties(true, 2, 2, 2));
        EvalActorsRequest tooManyRiders = new EvalActorsRequest(3, 1, 1, new EvalActorsRequest.Coordinates(19.8762, 75.3433), 2, "t1");
        assertThatThrownBy(() -> boundedService.createOrReuseActors(tooManyRiders))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("riders");
    }

    @Test
    void shouldReuseExistingActorsAndSeedRedisWithoutCreatingDuplicates() throws Exception {
        UserRepository userRepo = mock(UserRepository.class);
        RiderRepository riderRepo = mock(RiderRepository.class);
        RestaurantRepository restaurantRepo = mock(RestaurantRepository.class);
        CustomerRepository customerRepo = mock(CustomerRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);
        RiderLocationStore locationStore = mock(RiderLocationStore.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });

        Instant fixedNow = Instant.parse("2026-12-26T10:00:00Z");
        EvalActorService service = new EvalActorService(
                new EvalProperties(true, 10, 10, 10),
                userRepo, riderRepo, restaurantRepo, customerRepo,
                encoder, jwtService, locationStore, tx, Clock.fixed(fixedNow, ZoneOffset.UTC)
        );

        User existingRiderUser = new User("Eval Rider", "eval-rider-unit-0001@eval.tomatolive.internal", "hashed", Role.RIDER, "+919100000001");
        setField(existingRiderUser, "id", UUID.randomUUID());
        Rider existingRider = new Rider(existingRiderUser, 1);
        setField(existingRider, "id", UUID.randomUUID());

        when(userRepo.findByEmailIn(anyCollection())).thenReturn(List.of(existingRiderUser));
        when(riderRepo.findByUserIdIn(anyCollection())).thenReturn(List.of(existingRider));
        when(jwtService.generateToken(any())).thenReturn("signed-jwt-token");

        EvalActorsRequest req = new EvalActorsRequest(1, 0, 0, new EvalActorsRequest.Coordinates(19.8762, 75.3433), 2, "unit");
        EvalActorsResponse res = service.createOrReuseActors(req);

        assertThat(res.riders()).hasSize(1);
        assertThat(res.riders().get(0).id()).isEqualTo(existingRider.getId());
        assertThat(res.riders().get(0).capacity()).isEqualTo(2);
        assertThat(res.riders().get(0).token()).isEqualTo("signed-jwt-token");
        verify(locationStore).upsertLocation(
                eq(existingRider.getId()), anyDouble(), anyDouble(), eq(fixedNow), eq(RiderAvailabilityStatus.AVAILABLE)
        );
    }

    private EvalActorService buildService(EvalProperties props) {
        return new EvalActorService(
                props,
                mock(UserRepository.class),
                mock(RiderRepository.class),
                mock(RestaurantRepository.class),
                mock(CustomerRepository.class),
                mock(PasswordEncoder.class),
                mock(JwtService.class),
                mock(RiderLocationStore.class),
                mock(TransactionTemplate.class),
                Clock.systemUTC()
        );
    }

    private void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
