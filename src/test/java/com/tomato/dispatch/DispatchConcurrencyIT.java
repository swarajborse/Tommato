package com.tomato.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.customer.repository.CustomerRepository;
import com.tomato.dispatch.entity.DispatchHistory;
import com.tomato.dispatch.entity.DispatchOffer;
import com.tomato.dispatch.entity.DispatchOutboxEvent;
import com.tomato.dispatch.entity.DispatchWorkflow;
import com.tomato.dispatch.enums.DispatchHistoryEventType;
import com.tomato.dispatch.enums.DispatchOfferStatus;
import com.tomato.dispatch.enums.DispatchOutboxEventType;
import com.tomato.dispatch.enums.DispatchOutboxStatus;
import com.tomato.dispatch.enums.DispatchWorkflowStatus;
import com.tomato.dispatch.repository.DispatchHistoryRepository;
import com.tomato.dispatch.repository.DispatchOfferRepository;
import com.tomato.dispatch.repository.DispatchOutboxEventRepository;
import com.tomato.dispatch.repository.DispatchWorkflowRepository;
import com.tomato.dispatch.service.DispatchExpirationService;
import com.tomato.dispatch.service.DispatchWorkerService;
import com.tomato.order.entity.Order;
import com.tomato.order.enums.OrderStatus;
import com.tomato.order.repository.OrderIdempotencyRepository;
import com.tomato.order.repository.OrderItemRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.repository.OrderStatusHistoryRepository;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.PaymentWebhookAttemptRepository;
import com.tomato.payment.repository.PaymentWebhookEventRepository;
import com.tomato.restaurant.repository.RestaurantRepository;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.support.BasePostgresIT;
import com.tomato.user.repository.UserRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

class DispatchConcurrencyIT extends BasePostgresIT {

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private RiderLocationProperties locationProperties;
    @Autowired
    private DispatchOfferRepository offerRepository;
    @Autowired
    private DispatchWorkflowRepository workflowRepository;
    @Autowired
    private DispatchOutboxEventRepository outboxRepository;
    @Autowired
    private DispatchHistoryRepository historyRepository;
    @Autowired
    private DispatchWorkerService workerService;
    @Autowired
    private DispatchExpirationService expirationService;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private OrderItemRepository orderItemRepository;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderIdempotencyRepository orderIdempotencyRepository;
    @Autowired
    private PaymentRepository paymentRepository;
    @Autowired
    private PaymentWebhookEventRepository webhookEventRepository;
    @Autowired
    private PaymentWebhookAttemptRepository webhookAttemptRepository;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private RestaurantRepository restaurantRepository;
    @Autowired
    private RiderRepository riderRepository;
    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    @AfterEach
    void cleanup() {
        redisTemplate.delete(List.of(
                locationProperties.geoKey(),
                locationProperties.lastSeenKey(),
                locationProperties.availabilityKey()
        ));
        historyRepository.deleteAll();
        offerRepository.deleteAll();
        outboxRepository.deleteAll();
        workflowRepository.deleteAll();
        webhookAttemptRepository.deleteAll();
        webhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
        orderIdempotencyRepository.deleteAll();
        orderStatusHistoryRepository.deleteAll();
        orderItemRepository.deleteAll();
        orderRepository.deleteAll();
        customerRepository.deleteAll();
        restaurantRepository.deleteAll();
        riderRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(user -> !TEST_ADMIN_EMAIL.equalsIgnoreCase(user.getEmail()))
                .forEach(userRepository::delete);
    }

    @Test
    void scenario1_twoRidersAndDuplicateCallersRacingToAcceptSameOffer() throws Exception {
        String custToken = registerAndLogin("S1 Cust", "s1-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S1 Rest", "s1-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S1 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s1-rest@test.com");

        String r1Token = registerAndLogin("Rider One", "s1-r1@test.com", "RIDER", Map.of("capacity", 2));
        String r2Token = registerAndLogin("Rider Two", "s1-r2@test.com", "RIDER", Map.of("capacity", 2));
        UUID r1Id = getRiderId(r1Token);
        UUID r2Id = getRiderId(r2Token);

        pingRider(r1Token, r1Id, 19.8765, 75.3433);
        UUID orderId = createPayAndMarkReady(custToken, restToken, restId, "s1-order");

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1)
        );
        UUID offerId = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst().getId();

        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch ready = new CountDownLatch(3);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<HttpStatus> f1 = pool.submit(postAcceptTask(r1Id, offerId, r1Token, ready, start));
            Future<HttpStatus> f2 = pool.submit(postAcceptTask(r1Id, offerId, r1Token, ready, start));
            Future<HttpStatus> f3 = pool.submit(postAcceptTask(r1Id, offerId, r2Token, ready, start));

            ready.await();
            start.countDown();

            List<HttpStatus> r1Statuses = List.of(f1.get(), f2.get());
            assertThat(r1Statuses).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);
            assertThat(f3.get()).isEqualTo(HttpStatus.FORBIDDEN);
        } finally {
            pool.shutdownNow();
        }

        Order order = orderRepository.findWithItemsById(orderId).orElseThrow();
        assertThat(order.getAssignedRider().getId()).isEqualTo(r1Id);
        assertThat(riderRepository.findById(r1Id).orElseThrow().getAssignedOrderCount()).isEqualTo(1);
        assertThat(riderRepository.findById(r2Id).orElseThrow().getAssignedOrderCount()).isZero();
        assertThat(historyRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
                .filter(h -> h.getEventType() == DispatchHistoryEventType.OFFER_ACCEPTED)
                .count()).isEqualTo(1);
    }

    @Test
    void scenario2_twoOffersCompetingForSameOrderRejectedByDbConstraintsAndAcceptLock() throws Exception {
        String custToken = registerAndLogin("S2 Cust", "s2-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S2 Rest", "s2-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S2 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s2-rest@test.com");

        String r1Token = registerAndLogin("S2 R1", "s2-r1@test.com", "RIDER", Map.of("capacity", 2));
        String r2Token = registerAndLogin("S2 R2", "s2-r2@test.com", "RIDER", Map.of("capacity", 2));
        UUID r1Id = getRiderId(r1Token);
        UUID r2Id = getRiderId(r2Token);

        pingRider(r1Token, r1Id, 19.8764, 75.3433);
        UUID orderId = createPayAndMarkReady(custToken, restToken, restId, "s2-order");

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1)
        );
        DispatchOffer offer1 = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst();
        DispatchWorkflow wf = workflowRepository.findByOrderId(orderId).orElseThrow();
        Order order = orderRepository.findById(orderId).orElseThrow();
        Rider rider2 = riderRepository.findById(r2Id).orElseThrow();

        // DB partial unique index prevents a second active PENDING offer for the same order
        assertThatThrownBy(() -> offerRepository.saveAndFlush(new DispatchOffer(
                wf, order, rider2, DispatchOfferStatus.PENDING, 2,
                Instant.now(), Instant.now().plusSeconds(30)
        ))).isInstanceOf(DataIntegrityViolationException.class);

        // Concurrently race acceptance of offer1 against a second worker attempting dispatch for the same order
        pingRider(r2Token, r2Id, 19.8850, 75.3433);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<HttpStatus> acceptFuture = pool.submit(postAcceptTask(r1Id, offer1.getId(), r1Token, ready, start));
            Future<Boolean> workerFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                return workerService.executeDispatchForOrder(orderId, null);
            });

            ready.await();
            start.countDown();

            assertThat(acceptFuture.get()).isEqualTo(HttpStatus.OK);
            assertThat(workerFuture.get()).isFalse();
        } finally {
            pool.shutdownNow();
        }

        List<DispatchOffer> allOffers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId);
        assertThat(allOffers).hasSize(1);
        assertThat(allOffers.getFirst().getStatus()).isEqualTo(DispatchOfferStatus.ACCEPTED);
        assertThat(orderRepository.findWithItemsById(orderId).orElseThrow().getAssignedRider().getId()).isEqualTo(r1Id);
    }

    @Test
    void scenario3_twoOrdersCompetingForRiderFinalCapacitySlot() throws Exception {
        String custToken = registerAndLogin("S3 Cust", "s3-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S3 Rest", "s3-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S3 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s3-rest@test.com");

        // Rider has capacity=2 with 1 already assigned (only 1 remaining slot!)
        String rToken = registerAndLogin("S3 Rider", "s3-r1@test.com", "RIDER", Map.of("capacity", 2));
        UUID rId = getRiderId(rToken);
        Rider rider = riderRepository.findById(rId).orElseThrow();
        rider.setAssignedOrderCount(1);
        riderRepository.saveAndFlush(rider);

        pingRider(rToken, rId, 19.8765, 75.3433);

        UUID orderA = createPayAndMarkReady(custToken, restToken, restId, "s3-order-a");
        UUID orderB = createPayAndMarkReady(custToken, restToken, restId, "s3-order-b");

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderA)).hasSize(1);
            assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderB)).hasSize(1);
        });
        UUID offerA = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderA).getFirst().getId();
        UUID offerB = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderB).getFirst().getId();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<HttpStatus> fa = pool.submit(postAcceptTask(rId, offerA, rToken, ready, start));
            Future<HttpStatus> fb = pool.submit(postAcceptTask(rId, offerB, rToken, ready, start));

            ready.await();
            start.countDown();

            assertThat(List.of(fa.get(), fb.get())).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);
        } finally {
            pool.shutdownNow();
        }

        Rider updatedRider = riderRepository.findById(rId).orElseThrow();
        assertThat(updatedRider.getAssignedOrderCount()).isEqualTo(2);
        assertThat(updatedRider.getAvailabilityStatus()).isEqualTo(RiderAvailabilityStatus.BUSY);

        long assignedCountAcrossOrders = List.of(orderA, orderB).stream()
                .map(id -> orderRepository.findWithItemsById(id).orElseThrow().getAssignedRider())
                .filter(ar -> ar != null)
                .count();
        assertThat(assignedCountAcrossOrders).isEqualTo(1L);
    }

    @Test
    void scenario4_twoWorkersProcessingSameDispatchOutboxEventCreateSingleOffer() throws Exception {
        String custToken = registerAndLogin("S4 Cust", "s4-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S4 Rest", "s4-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S4 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s4-rest@test.com");

        // No riders online initially -> workflow hits EXHAUSTED
        UUID orderId = createPayAndMarkReady(custToken, restToken, restId, "s4-order");
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(workflowRepository.findByOrderId(orderId).orElseThrow().getStatus())
                        .isEqualTo(DispatchWorkflowStatus.EXHAUSTED)
        );

        String rToken = registerAndLogin("S4 Rider", "s4-r1@test.com", "RIDER", Map.of("capacity", 2));
        UUID rId = getRiderId(rToken);
        pingRider(rToken, rId, 19.8765, 75.3433);

        // Prepare fresh retry workflow + outbox event held back from 1s scheduler (nextAttemptAt far enough)
        Order order = orderRepository.findById(orderId).orElseThrow();
        DispatchWorkflow wf = workflowRepository.findByOrderId(orderId).orElseThrow();
        wf.setStatus(DispatchWorkflowStatus.PENDING);
        wf.setNextRetryAt(null);
        workflowRepository.saveAndFlush(wf);

        DispatchOutboxEvent manualEvent = outboxRepository.saveAndFlush(new DispatchOutboxEvent(
                order,
                DispatchOutboxEventType.WORKFLOW_RETRY,
                "MANUAL_RACE:" + orderId,
                Instant.now().plusSeconds(60)
        ));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> w1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return workerService.processOutboxEvent(manualEvent.getId());
            });
            Future<Boolean> w2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return workerService.executeDispatchForOrder(orderId, null);
            });

            ready.await();
            start.countDown();

            int createdWins = (w1.get() ? 1 : 0) + (w2.get() ? 1 : 0);
            assertThat(createdWins).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1);
    }

    @Test
    void scenario5_acceptanceRacingWithOfferExpirationNeverAcceptsExpiredOffer() throws Exception {
        String custToken = registerAndLogin("S5 Cust", "s5-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S5 Rest", "s5-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S5 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s5-rest@test.com");
        String rToken = registerAndLogin("S5 Rider", "s5-r1@test.com", "RIDER", Map.of("capacity", 2));
        UUID rId = getRiderId(rToken);
        pingRider(rToken, rId, 19.8765, 75.3433);

        UUID orderId = createPayAndMarkReady(custToken, restToken, restId, "s5-order");
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1)
        );
        UUID offerId = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst().getId();

        // Offer expires just now -> race late acceptance against background expiration worker
        jdbcTemplate.update(
                "UPDATE dispatch_offers SET expires_at = NOW() - INTERVAL '50 milliseconds' WHERE id = ?",
                offerId
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<HttpStatus> acceptFuture = pool.submit(postAcceptTask(rId, offerId, rToken, ready, start));
            Future<Boolean> expireFuture = pool.submit(() -> {
                ready.countDown();
                start.await();
                return expirationService.expireSingleOffer(offerId);
            });

            ready.await();
            start.countDown();

            assertThat(acceptFuture.get()).isEqualTo(HttpStatus.CONFLICT);
            expireFuture.get();
        } finally {
            pool.shutdownNow();
        }

        // Wait briefly in case scheduler also ran, verify offer is EXPIRED and order stays unassigned
        DispatchOffer expiredOffer = offerRepository.findById(offerId).orElseThrow();
        assertThat(expiredOffer.getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
        assertThat(orderRepository.findWithItemsById(orderId).orElseThrow().getAssignedRider()).isNull();
        assertThat(riderRepository.findById(rId).orElseThrow().getAssignedOrderCount()).isZero();
    }

    @Test
    void scenario6_duplicateReadyEventsAndConcurrentDeliveredReleaseCapacityOnce() throws Exception {
        String custToken = registerAndLogin("S6 Cust", "s6-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S6 Rest", "s6-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S6 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s6-rest@test.com");
        String rToken = registerAndLogin("S6 Rider", "s6-r1@test.com", "RIDER", Map.of("capacity", 2));
        UUID rId = getRiderId(rToken);
        pingRider(rToken, rId, 19.8765, 75.3433);

        UUID orderId = createAndPayAndAcceptOrder(custToken, restToken, restId, "s6-order");

        // 4 concurrent calls transitioning ACCEPTED -> READY
        ExecutorService readyPool = Executors.newFixedThreadPool(4);
        CountDownLatch readyLatch = new CountDownLatch(4);
        CountDownLatch readyStart = new CountDownLatch(1);
        List<Future<HttpStatus>> readyResults = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                readyResults.add(readyPool.submit(() -> {
                    readyLatch.countDown();
                    readyStart.await();
                    return postStatus(orderId, restToken, "READY", "Concurrent ready");
                }));
            }
            readyLatch.await();
            readyStart.countDown();

            List<HttpStatus> statuses = new ArrayList<>();
            for (Future<HttpStatus> f : readyResults) {
                statuses.add(f.get());
            }
            assertThat(statuses.stream().filter(s -> s == HttpStatus.OK).count()).isEqualTo(1);
            assertThat(statuses.stream().filter(s -> s == HttpStatus.CONFLICT).count()).isEqualTo(3);
        } finally {
            readyPool.shutdownNow();
        }

        // Only 1 workflow and 1 ORDER_READY outbox record created
        assertThat(workflowRepository.findByOrderId(orderId)).isPresent();
        List<DispatchOutboxEvent> orderReadyEvents = outboxRepository.findByOrderIdOrderByCreatedAtAsc(orderId).stream()
                .filter(e -> e.getEventType() == DispatchOutboxEventType.ORDER_READY)
                .toList();
        assertThat(orderReadyEvents).hasSize(1);

        // Wait for offer, accept it, move to PICKED_UP, then race two DELIVERED transitions
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1)
        );
        UUID offerId = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst().getId();
        assertThat(postAcceptSync(rId, offerId, rToken)).isEqualTo(HttpStatus.OK);
        assertThat(postStatus(orderId, rToken, "PICKED_UP", "Picked up")).isEqualTo(HttpStatus.OK);

        ExecutorService delivPool = Executors.newFixedThreadPool(2);
        CountDownLatch delivReady = new CountDownLatch(2);
        CountDownLatch delivStart = new CountDownLatch(1);
        try {
            Future<HttpStatus> d1 = delivPool.submit(() -> {
                delivReady.countDown();
                delivStart.await();
                return postStatus(orderId, rToken, "DELIVERED", "Delivered");
            });
            Future<HttpStatus> d2 = delivPool.submit(() -> {
                delivReady.countDown();
                delivStart.await();
                return postStatus(orderId, rToken, "DELIVERED", "Delivered");
            });
            delivReady.await();
            delivStart.countDown();

            assertThat(List.of(d1.get(), d2.get())).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);
        } finally {
            delivPool.shutdownNow();
        }

        // Capacity released ONCE (0, not -1!)
        Rider releasedRider = riderRepository.findById(rId).orElseThrow();
        assertThat(releasedRider.getAssignedOrderCount()).isZero();
        assertThat(orderRepository.findById(orderId).orElseThrow().isCapacityReleased()).isTrue();
    }

    @Test
    void scenario7_twoExpirationWorkersProcessingSameExpiredOfferExpireOnceAndCascadeOnce() throws Exception {
        String custToken = registerAndLogin("S7 Cust", "s7-cust@test.com", "CUSTOMER", Map.of());
        String restToken = registerAndLogin("S7 Rest", "s7-rest@test.com", "RESTAURANT", Map.of(
                "restaurantName", "S7 Kitchen", "address", "Main", "latitude", 19.8762, "longitude", 75.3433
        ));
        UUID restId = getRestaurantIdByEmail("s7-rest@test.com");

        String r1Token = registerAndLogin("S7 R1", "s7-r1@test.com", "RIDER", Map.of("capacity", 1));
        String r2Token = registerAndLogin("S7 R2", "s7-r2@test.com", "RIDER", Map.of("capacity", 1));
        UUID r1Id = getRiderId(r1Token);
        UUID r2Id = getRiderId(r2Token);

        pingRider(r1Token, r1Id, 19.8765, 75.3433);
        pingRider(r2Token, r2Id, 19.8900, 75.3433);

        UUID orderId = createPayAndMarkReady(custToken, restToken, restId, "s7-order");
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId)).hasSize(1)
        );
        UUID offer1Id = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId).getFirst().getId();

        jdbcTemplate.update(
                "UPDATE dispatch_offers SET expires_at = NOW() - INTERVAL '5 seconds' WHERE id = ?",
                offer1Id
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> e1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return expirationService.expireSingleOffer(offer1Id);
            });
            Future<Boolean> e2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return expirationService.expireSingleOffer(offer1Id);
            });

            ready.await();
            start.countDown();

            int wins = (e1.get() ? 1 : 0) + (e2.get() ? 1 : 0);
            assertThat(wins).isLessThanOrEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // Wait for async cascade to R2
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByAttemptNumberAsc(orderId);
            assertThat(offers).hasSize(2);
            assertThat(offers.get(0).getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
            assertThat(offers.get(1).getRider().getId()).isEqualTo(r2Id);
            assertThat(offers.get(1).getStatus()).isEqualTo(DispatchOfferStatus.PENDING);
        });

        List<DispatchHistory> expiredHistory = historyRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
                .filter(h -> h.getEventType() == DispatchHistoryEventType.OFFER_EXPIRED)
                .toList();
        assertThat(expiredHistory).hasSize(1);
        assertThat(outboxRepository.findByDedupeKey("OFFER_EXPIRED:" + offer1Id)).isPresent();
    }

    private Callable<HttpStatus> postAcceptTask(
            UUID riderId,
            UUID offerId,
            String token,
            CountDownLatch ready,
            CountDownLatch start
    ) {
        return () -> {
            ready.countDown();
            start.await();
            return postAcceptSync(riderId, offerId, token);
        };
    }

    private HttpStatus postAcceptSync(UUID riderId, UUID offerId, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<String> res = restTemplate.exchange(
                "/api/riders/" + riderId + "/offers/" + offerId + "/accept",
                HttpMethod.POST,
                new HttpEntity<>(null, headers),
                String.class
        );
        return HttpStatus.valueOf(res.getStatusCode().value());
    }

    private HttpStatus postStatus(UUID orderId, String token, String status, String reason) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> res = restTemplate.exchange(
                "/api/orders/" + orderId + "/status",
                HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(Map.of("status", status, "reason", reason)), headers),
                String.class
        );
        return HttpStatus.valueOf(res.getStatusCode().value());
    }

    private UUID createPayAndMarkReady(String custToken, String restToken, UUID restId, String key) throws Exception {
        UUID orderId = createAndPayAndAcceptOrder(custToken, restToken, restId, key);
        assertThat(postStatus(orderId, restToken, "READY", "Prepared")).isEqualTo(HttpStatus.OK);
        return orderId;
    }

    private UUID createAndPayAndAcceptOrder(String custToken, String restToken, UUID restId, String key)
            throws Exception {
        HttpHeaders custHeaders = new HttpHeaders();
        custHeaders.setBearerAuth(custToken);
        custHeaders.setContentType(MediaType.APPLICATION_JSON);
        custHeaders.set("Idempotency-Key", key);

        ResponseEntity<String> createRes = restTemplate.exchange(
                "/api/orders",
                HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(Map.of(
                        "restaurant_id", restId.toString(),
                        "items", List.of(Map.of(
                                "item_name", "Pizza",
                                "quantity", 2,
                                "unit_price", new BigDecimal("250.00")
                        )),
                        "delivery_address", "Concurrency Ave",
                        "delivery_latitude", 19.8780,
                        "delivery_longitude", 75.3440
                )), custHeaders),
                String.class
        );
        assertThat(createRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID orderId = UUID.fromString(
                objectMapper.readTree(createRes.getBody()).path("data").path("id").asText()
        );

        HttpHeaders payHeaders = new HttpHeaders();
        payHeaders.setBearerAuth(custToken);
        payHeaders.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> initRes = restTemplate.exchange(
                "/api/payments/initiate",
                HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(Map.of("order_id", orderId.toString())), payHeaders),
                String.class
        );
        assertThat(initRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String webhookBody = objectMapper.writeValueAsString(Map.of(
                "id", "evt_" + orderId,
                "type", "payment.succeeded",
                "data", Map.of(
                        "order_id", orderId.toString(),
                        "amount", new BigDecimal("500.00")
                )
        ));
        long ts = Instant.now().getEpochSecond();
        String sig = "t=" + ts + ",v1=" + hmacSha256Hex(TEST_WEBHOOK_SECRET, ts + "." + webhookBody);

        HttpHeaders hookHeaders = new HttpHeaders();
        hookHeaders.setContentType(MediaType.APPLICATION_JSON);
        hookHeaders.set("X-Signature", sig);
        ResponseEntity<String> hookRes = restTemplate.exchange(
                "/api/payments/webhook",
                HttpMethod.POST,
                new HttpEntity<>(webhookBody, hookHeaders),
                String.class
        );
        assertThat(hookRes.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(postStatus(orderId, restToken, "ACCEPTED", "Paid order accepted")).isEqualTo(HttpStatus.OK);
        return orderId;
    }

    private void pingRider(String riderToken, UUID riderId, double lat, double lng) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(riderToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> res = restTemplate.exchange(
                "/api/riders/" + riderId + "/location",
                HttpMethod.POST,
                new HttpEntity<>("{\"lat\": " + lat + ", \"lng\": " + lng + ", \"accuracy\": 5.0}", headers),
                String.class
        );
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private UUID getRiderId(String token) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<String> res = restTemplate.exchange(
                "/api/riders/me",
                HttpMethod.GET,
                new HttpEntity<>(null, headers),
                String.class
        );
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode data = objectMapper.readTree(res.getBody()).path("data");
        return UUID.fromString(data.path("riderId").asText());
    }

    private UUID getRestaurantIdByEmail(String email) {
        var restUser = userRepository.findByEmailIgnoreCase(email).orElseThrow();
        return restaurantRepository.findByUserId(restUser.getId()).orElseThrow().getId();
    }

    private String registerAndLogin(String name, String email, String role, Map<String, Object> extraFields)
            throws Exception {
        var payload = new java.util.HashMap<String, Object>();
        payload.put("name", name);
        payload.put("email", email);
        payload.put("password", "StrongPassword123");
        payload.put("phone", "9876543210");
        payload.put("role", role);
        payload.putAll(extraFields);

        HttpHeaders jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> regRes = restTemplate.exchange(
                "/api/auth/register",
                HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(payload), jsonHeaders),
                String.class
        );
        assertThat(regRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<String> loginRes = restTemplate.exchange(
                "/api/auth/login",
                HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(Map.of(
                        "email", email,
                        "password", "StrongPassword123"
                )), jsonHeaders),
                String.class
        );
        assertThat(loginRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        return objectMapper.readTree(loginRes.getBody()).path("data").path("accessToken").asText();
    }

    private String hmacSha256Hex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
