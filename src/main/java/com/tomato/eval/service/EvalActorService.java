package com.tomato.eval.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.DuplicateResourceException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.customer.entity.Customer;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.eval.config.EvalProperties;
import com.tomato.eval.dto.EvalActorsRequest;
import com.tomato.eval.dto.EvalActorsResponse;
import com.tomato.eval.dto.EvalActorsResponse.EvalCustomerDto;
import com.tomato.eval.dto.EvalActorsResponse.EvalRestaurantDto;
import com.tomato.eval.dto.EvalActorsResponse.EvalRiderDto;
import com.tomato.restaurant.entity.Restaurant;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationStore;
import com.tomato.security.authentication.UserPrincipal;
import com.tomato.security.jwt.JwtService;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Service
public class EvalActorService {

    private static final Logger log = LoggerFactory.getLogger(EvalActorService.class);
    private static final String DEFAULT_NAMESPACE = "default";
    private static final String EVAL_DOMAIN = "@eval.tomatolive.internal";
    private static final double MIN_GEO_LAT = -85.0;
    private static final double MAX_GEO_LAT = 85.0;
    private static final double KM_PER_DEGREE_LAT = 111.32;
    private static final double GOLDEN_ANGLE_RAD = 2.399963229728653;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final EvalProperties properties;
    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final RestaurantRepository restaurantRepository;
    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RiderLocationStore riderLocationStore;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public EvalActorService(
            EvalProperties properties,
            UserRepository userRepository,
            RiderRepository riderRepository,
            RestaurantRepository restaurantRepository,
            CustomerRepository customerRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            RiderLocationStore riderLocationStore,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.restaurantRepository = restaurantRepository;
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.riderLocationStore = riderLocationStore;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public EvalActorsResponse createOrReuseActors(EvalActorsRequest request) {
        if (!properties.enabled()) {
            throw new ResourceNotFoundException("Evaluation actor endpoint is disabled");
        }
        validateRequestBounds(request);

        String namespace = StringUtils.hasText(request.namespace()) ? request.namespace() : DEFAULT_NAMESPACE;
        double baseLat = request.near().lat();
        double baseLng = request.near().lng();

        // Persisting actors and syncing Redis are separated so DB locks are never held during Redis I/O.
        PersistedBatch batch = transactionTemplate.execute(status ->
                persistActorsAtomically(request, namespace, baseLat, baseLng)
        );
        if (batch == null) {
            throw new IllegalStateException("Failed to persist evaluation actors");
        }

        Instant now = Instant.now(clock);
        List<UUID> becameAvailableIds = new ArrayList<>();
        List<UUID> becameBusyIds = new ArrayList<>();

        for (RiderSeed seed : batch.riders()) {
            RiderAvailabilityStatus redisStatus = seed.hasRemainingCapacity()
                    ? RiderAvailabilityStatus.AVAILABLE
                    : RiderAvailabilityStatus.BUSY;
            riderLocationStore.upsertLocation(seed.riderId(), seed.lat(), seed.lng(), now, redisStatus);
            if (redisStatus == RiderAvailabilityStatus.AVAILABLE) {
                becameAvailableIds.add(seed.riderId());
            } else {
                becameBusyIds.add(seed.riderId());
            }
        }

        if (!becameAvailableIds.isEmpty() || !becameBusyIds.isEmpty()) {
            transactionTemplate.executeWithoutResult(status -> {
                for (UUID riderId : becameAvailableIds) {
                    riderRepository.syncOnlineTransition(riderId, RiderAvailabilityStatus.AVAILABLE, now);
                }
                for (UUID riderId : becameBusyIds) {
                    riderRepository.syncOnlineTransition(riderId, RiderAvailabilityStatus.BUSY, now);
                }
            });
        }

        List<EvalRiderDto> riderDtos = batch.riders().stream()
                .map(s -> new EvalRiderDto(s.riderId(), s.userId(), s.token(), s.capacity(), s.lat(), s.lng()))
                .toList();

        log.info(
                "Prepared evaluation actors: namespace={} riders={} restaurants={} customers={} capacity={}",
                namespace,
                riderDtos.size(),
                batch.restaurants().size(),
                batch.customers().size(),
                request.riderCapacity()
        );
        return new EvalActorsResponse(riderDtos, batch.restaurants(), batch.customers());
    }

    private void validateRequestBounds(EvalActorsRequest request) {
        if (request == null || request.near() == null) {
            throw new BadRequestException("Evaluation request and near coordinates are required");
        }
        if (request.riders() > properties.maxRiders()) {
            throw new BadRequestException("Requested riders exceeds maximum allowed (" + properties.maxRiders() + ")");
        }
        if (request.restaurants() > properties.maxRestaurants()) {
            throw new BadRequestException(
                    "Requested restaurants exceeds maximum allowed (" + properties.maxRestaurants() + ")"
            );
        }
        if (request.customers() > properties.maxCustomers()) {
            throw new BadRequestException(
                    "Requested customers exceeds maximum allowed (" + properties.maxCustomers() + ")"
            );
        }
        double lat = request.near().lat();
        double lng = request.near().lng();
        if (!Double.isFinite(lat) || lat < -90.0 || lat > 90.0
                || !Double.isFinite(lng) || lng < -180.0 || lng > 180.0) {
            throw new BadRequestException("near coordinates must be finite valid latitude/longitude values");
        }
    }

    private PersistedBatch persistActorsAtomically(
            EvalActorsRequest request,
            String namespace,
            double baseLat,
            double baseLng
    ) {
        List<String> riderEmails = buildEmails("rider", namespace, request.riders());
        List<String> restaurantEmails = buildEmails("restaurant", namespace, request.restaurants());
        List<String> customerEmails = buildEmails("customer", namespace, request.customers());

        List<String> allEmails = new ArrayList<>(riderEmails.size() + restaurantEmails.size() + customerEmails.size());
        allEmails.addAll(riderEmails);
        allEmails.addAll(restaurantEmails);
        allEmails.addAll(customerEmails);

        Map<String, User> usersByEmail = allEmails.isEmpty()
                ? Map.of()
                : userRepository.findByEmailIn(allEmails).stream()
                        .collect(Collectors.toMap(User::getEmail, Function.identity()));

        // Encode one ephemeral CSPRNG secret per batch with BCrypt; plaintext is discarded immediately.
        String ephemeralPasswordHash = null;
        if (usersByEmail.size() < allEmails.size()) {
            ephemeralPasswordHash = passwordEncoder.encode(generateEphemeralSecret());
        }

        List<User> usersToCreate = new ArrayList<>();
        Map<String, User> resolvedUsers = new HashMap<>(usersByEmail);

        prepareMissingUsers(riderEmails, Role.RIDER, "Eval Rider", "1", namespace, ephemeralPasswordHash, resolvedUsers, usersToCreate);
        prepareMissingUsers(restaurantEmails, Role.RESTAURANT, "Eval Restaurant", "2", namespace, ephemeralPasswordHash, resolvedUsers, usersToCreate);
        prepareMissingUsers(customerEmails, Role.CUSTOMER, "Eval Customer", "3", namespace, ephemeralPasswordHash, resolvedUsers, usersToCreate);

        if (!usersToCreate.isEmpty()) {
            for (User saved : userRepository.saveAllAndFlush(usersToCreate)) {
                resolvedUsers.put(saved.getEmail(), saved);
            }
        }

        List<RiderSeed> riders = upsertRiders(riderEmails, resolvedUsers, request.riderCapacity(), baseLat, baseLng);
        List<EvalRestaurantDto> restaurants = upsertRestaurants(restaurantEmails, resolvedUsers, namespace, baseLat, baseLng);
        List<EvalCustomerDto> customers = upsertCustomers(customerEmails, resolvedUsers);

        return new PersistedBatch(riders, restaurants, customers);
    }

    private void prepareMissingUsers(
            List<String> emails,
            Role expectedRole,
            String displayPrefix,
            String roleDigit,
            String namespace,
            String ephemeralPasswordHash,
            Map<String, User> resolvedUsers,
            List<User> usersToCreate
    ) {
        for (int i = 0; i < emails.size(); i++) {
            String email = emails.get(i);
            User existing = resolvedUsers.get(email);
            if (existing != null) {
                if (existing.getRole() != expectedRole) {
                    throw new DuplicateResourceException("Evaluation email conflicts with an account of a different role");
                }
                if (!existing.isActive()) {
                    existing.setActive(true);
                    usersToCreate.add(existing);
                }
                continue;
            }
            int seq = i + 1;
            String phone = "+919" + roleDigit + String.format("%08d", seq);
            User created = new User(
                    displayPrefix + " " + namespace + " #" + seq,
                    email,
                    ephemeralPasswordHash,
                    expectedRole,
                    phone
            );
            usersToCreate.add(created);
        }
    }

    private List<RiderSeed> upsertRiders(
            List<String> emails,
            Map<String, User> usersByEmail,
            int requestedCapacity,
            double baseLat,
            double baseLng
    ) {
        if (emails.isEmpty()) {
            return List.of();
        }
        List<UUID> userIds = emails.stream().map(e -> usersByEmail.get(e).getId()).toList();
        Map<UUID, Rider> existingByUserId = riderRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.toMap(r -> r.getUser().getId(), Function.identity()));

        List<Rider> toSave = new ArrayList<>();
        List<Rider> ordered = new ArrayList<>(emails.size());
        for (String email : emails) {
            User user = usersByEmail.get(email);
            Rider rider = existingByUserId.get(user.getId());
            if (rider == null) {
                rider = new Rider(user, requestedCapacity);
                toSave.add(rider);
            } else {
                int assigned = rider.getAssignedOrderCount() != null ? rider.getAssignedOrderCount() : 0;
                if (assigned > requestedCapacity) {
                    throw new BadRequestException(
                            "Requested rider_capacity (" + requestedCapacity
                                    + ") is below existing active assigned_order_count (" + assigned + ")"
                    );
                }
                boolean changed = false;
                if (!rider.getCapacity().equals(requestedCapacity)) {
                    rider.setCapacity(requestedCapacity);
                    changed = true;
                }
                if (!rider.isActive()) {
                    rider.setActive(true);
                    changed = true;
                }
                if (!rider.isOperationallyAvailable()) {
                    rider.setOperationallyAvailable(true);
                    changed = true;
                }
                if (changed) {
                    toSave.add(rider);
                }
            }
            ordered.add(rider);
        }

        if (!toSave.isEmpty()) {
            riderRepository.saveAllAndFlush(toSave);
        }

        List<RiderSeed> seeds = new ArrayList<>(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            Rider rider = ordered.get(i);
            User user = rider.getUser();
            double[] coords = offsetCoordinate(baseLat, baseLng, i, 0.15, 2.2, ordered.size());
            String token = jwtService.generateToken(UserPrincipal.from(user));
            seeds.add(new RiderSeed(
                    rider.getId(),
                    user.getId(),
                    token,
                    rider.getCapacity(),
                    coords[0],
                    coords[1],
                    rider.hasRemainingCapacity()
            ));
        }
        return seeds;
    }

    private List<EvalRestaurantDto> upsertRestaurants(
            List<String> emails,
            Map<String, User> usersByEmail,
            String namespace,
            double baseLat,
            double baseLng
    ) {
        if (emails.isEmpty()) {
            return List.of();
        }
        List<UUID> userIds = emails.stream().map(e -> usersByEmail.get(e).getId()).toList();
        Map<UUID, Restaurant> existingByUserId = restaurantRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.toMap(r -> r.getUser().getId(), Function.identity()));

        List<Restaurant> toSave = new ArrayList<>();
        List<Restaurant> ordered = new ArrayList<>(emails.size());
        for (int i = 0; i < emails.size(); i++) {
            User user = usersByEmail.get(emails.get(i));
            double[] coords = offsetCoordinate(baseLat, baseLng, i, 0.05, 1.2, emails.size());
            Restaurant restaurant = existingByUserId.get(user.getId());
            if (restaurant == null) {
                restaurant = new Restaurant(
                        user,
                        "Eval Kitchen " + namespace + " #" + (i + 1),
                        "Evaluation Zone " + (i + 1) + ", Tomato City",
                        coords[0],
                        coords[1]
                );
                toSave.add(restaurant);
            } else {
                restaurant.setLatitude(coords[0]);
                restaurant.setLongitude(coords[1]);
                restaurant.setActive(true);
                toSave.add(restaurant);
            }
            ordered.add(restaurant);
        }

        if (!toSave.isEmpty()) {
            restaurantRepository.saveAllAndFlush(toSave);
        }

        List<EvalRestaurantDto> dtos = new ArrayList<>(ordered.size());
        for (Restaurant r : ordered) {
            User user = r.getUser();
            dtos.add(new EvalRestaurantDto(
                    r.getId(),
                    user.getId(),
                    jwtService.generateToken(UserPrincipal.from(user)),
                    r.getName(),
                    r.getLatitude(),
                    r.getLongitude()
            ));
        }
        return dtos;
    }

    private List<EvalCustomerDto> upsertCustomers(
            List<String> emails,
            Map<String, User> usersByEmail
    ) {
        if (emails.isEmpty()) {
            return List.of();
        }
        List<UUID> userIds = emails.stream().map(e -> usersByEmail.get(e).getId()).toList();
        Map<UUID, Customer> existingByUserId = customerRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.toMap(c -> c.getUser().getId(), Function.identity()));

        List<Customer> toSave = new ArrayList<>();
        List<Customer> ordered = new ArrayList<>(emails.size());
        for (String email : emails) {
            User user = usersByEmail.get(email);
            Customer customer = existingByUserId.get(user.getId());
            if (customer == null) {
                customer = new Customer(user);
                toSave.add(customer);
            }
            ordered.add(customer);
        }

        if (!toSave.isEmpty()) {
            customerRepository.saveAllAndFlush(toSave);
        }

        List<EvalCustomerDto> dtos = new ArrayList<>(ordered.size());
        for (Customer c : ordered) {
            User user = c.getUser();
            dtos.add(new EvalCustomerDto(
                    c.getId(),
                    user.getId(),
                    jwtService.generateToken(UserPrincipal.from(user))
            ));
        }
        return dtos;
    }

    private List<String> buildEmails(String rolePrefix, String namespace, int count) {
        List<String> emails = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            emails.add("eval-" + rolePrefix + "-" + namespace + "-" + String.format("%04d", i) + EVAL_DOMAIN);
        }
        return emails;
    }

    private double[] offsetCoordinate(
            double baseLat,
            double baseLng,
            int index,
            double minRadiusKm,
            double maxRadiusKm,
            int total
    ) {
        double fraction = total <= 1 ? 0.0 : (double) (index + 1) / (double) total;
        double radiusKm = minRadiusKm + (maxRadiusKm - minRadiusKm) * Math.sqrt(fraction);
        double angle = index * GOLDEN_ANGLE_RAD;
        double dLat = (radiusKm * Math.cos(angle)) / KM_PER_DEGREE_LAT;
        double safeCosLat = Math.max(0.15, Math.abs(Math.cos(Math.toRadians(baseLat))));
        double dLng = (radiusKm * Math.sin(angle)) / (KM_PER_DEGREE_LAT * safeCosLat);

        double lat = Math.max(MIN_GEO_LAT, Math.min(MAX_GEO_LAT, baseLat + dLat));
        double lng = baseLng + dLng;
        if (lng > 180.0) {
            lng -= 360.0;
        } else if (lng < -180.0) {
            lng += 360.0;
        }
        return new double[]{round6(lat), round6(lng)};
    }

    private double round6(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }

    private String generateEphemeralSecret() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "Aa1!";
    }

    private record RiderSeed(
            UUID riderId,
            UUID userId,
            String token,
            int capacity,
            double lat,
            double lng,
            boolean hasRemainingCapacity
    ) {
    }

    private record PersistedBatch(
            List<RiderSeed> riders,
            List<EvalRestaurantDto> restaurants,
            List<EvalCustomerDto> customers
    ) {
    }
}
