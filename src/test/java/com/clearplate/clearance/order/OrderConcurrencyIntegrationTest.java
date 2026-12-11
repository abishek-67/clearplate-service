package com.clearplate.clearance.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.clearplate.clearance.auth.RefreshTokenRepository;
import com.clearplate.clearance.auth.Role;
import com.clearplate.clearance.auth.User;
import com.clearplate.clearance.auth.UserRepository;
import com.clearplate.clearance.auth.dto.AuthResponse;
import com.clearplate.clearance.auth.dto.RegisterRequest;
import com.clearplate.clearance.listing.ClearanceListing;
import com.clearplate.clearance.listing.ClearanceListingRepository;
import com.clearplate.clearance.listing.ListingStatus;
import com.clearplate.clearance.order.dto.CreateOrderRequest;
import com.clearplate.clearance.order.dto.OrderItemRequest;
import com.clearplate.clearance.order.dto.OrderResponse;
import com.clearplate.clearance.store.Store;
import com.clearplate.clearance.store.StoreRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderConcurrencyIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private StoreRepository storeRepository;

    @Autowired
    private ClearanceListingRepository listingRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @BeforeEach
    void cleanDatabase() {
        idempotencyKeyRepository.deleteAll();
        orderRepository.deleteAll();
        listingRepository.deleteAll();
        storeRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void thirtyConcurrentRequestsForFiveUnits_zeroOverselling() throws Exception {
        AuthResponse ownerAuth = registerUser("conc-owner@clearplate.io", "OwnerPass123!", "Owner", Role.STORE_OWNER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Store store = saveStore(owner, "Flash Bakery");
        ClearanceListing listing = saveListing(store, "Limited Cake", 5);

        int threadCount = 30;
        List<String> customerTokens = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            AuthResponse customer = registerUser(
                    "buyer-" + i + "@clearplate.io", "BuyerPass123!", "Buyer " + i, Role.CUSTOMER);
            customerTokens.add(customer.accessToken());
        }

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            final String token = customerTokens.get(i);
            final String idempotencyKey = "oversell-key-" + i;
            Callable<Integer> task = () -> {
                readyLatch.countDown();
                startLatch.await(10, TimeUnit.SECONDS);

                HttpHeaders headers = new HttpHeaders();
                headers.setBearerAuth(token);
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("Idempotency-Key", idempotencyKey);

                CreateOrderRequest request = new CreateOrderRequest(
                        List.of(new OrderItemRequest(listing.getId(), 1)));
                ResponseEntity<String> response = restTemplate.postForEntity(
                        "/api/v1/orders", new HttpEntity<>(request, headers), String.class);
                return response.getStatusCode().value();
            };
            futures.add(executor.submit(task));
        }

        assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
        startLatch.countDown();

        int createdCount = 0;
        int conflictCount = 0;
        for (Future<Integer> future : futures) {
            int status = future.get(30, TimeUnit.SECONDS);
            if (status == HttpStatus.CREATED.value()) {
                createdCount++;
            } else if (status == HttpStatus.CONFLICT.value()) {
                conflictCount++;
            } else {
                throw new AssertionError("Unexpected HTTP status under contention: " + status);
            }
        }
        executor.shutdown();

        assertThat(createdCount).isEqualTo(5);
        assertThat(conflictCount).isEqualTo(25);

        ClearanceListing updatedListing = listingRepository.findById(listing.getId()).orElseThrow();
        assertThat(updatedListing.getAvailableQty()).isZero();
        assertThat(updatedListing.getStatus()).isEqualTo(ListingStatus.SOLD_OUT);
        assertThat(orderRepository.count()).isEqualTo(5);
    }

    @Test
    void twentyConcurrentReversedMultiItemCarts_zeroDeadlocks() throws Exception {
        AuthResponse ownerAuth = registerUser("dl-owner@clearplate.io", "OwnerPass123!", "DL Owner", Role.STORE_OWNER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Store store = saveStore(owner, "Deadlock-Free Deli");

        ClearanceListing itemA = saveListing(store, "Item A", 30);
        ClearanceListing itemB = saveListing(store, "Item B", 30);

        int threadCount = 20;
        List<String> customerTokens = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            AuthResponse customer = registerUser(
                    "cart-buyer-" + i + "@clearplate.io", "BuyerPass123!", "Cart Buyer " + i, Role.CUSTOMER);
            customerTokens.add(customer.accessToken());
        }

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<ResponseEntity<OrderResponse>>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            final String token = customerTokens.get(i);
            Callable<ResponseEntity<OrderResponse>> task = () -> {
                readyLatch.countDown();
                startLatch.await(10, TimeUnit.SECONDS);

                HttpHeaders headers = new HttpHeaders();
                headers.setBearerAuth(token);
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("Idempotency-Key", "reversed-cart-" + idx);

                List<OrderItemRequest> items = (idx % 2 == 0)
                        ? List.of(new OrderItemRequest(itemA.getId(), 1), new OrderItemRequest(itemB.getId(), 1))
                        : List.of(new OrderItemRequest(itemB.getId(), 1), new OrderItemRequest(itemA.getId(), 1));

                return restTemplate.postForEntity(
                        "/api/v1/orders",
                        new HttpEntity<>(new CreateOrderRequest(items), headers),
                        OrderResponse.class
                );
            };
            futures.add(executor.submit(task));
        }

        assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
        startLatch.countDown();

        for (Future<ResponseEntity<OrderResponse>> future : futures) {
            ResponseEntity<OrderResponse> response = future.get(30, TimeUnit.SECONDS);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(response.getBody()).isNotNull();
            assertThat(response.getBody().items()).hasSize(2);
        }
        executor.shutdown();

        ClearanceListing updatedA = listingRepository.findById(itemA.getId()).orElseThrow();
        ClearanceListing updatedB = listingRepository.findById(itemB.getId()).orElseThrow();
        assertThat(updatedA.getAvailableQty()).isEqualTo(10);
        assertThat(updatedB.getAvailableQty()).isEqualTo(10);
        assertThat(orderRepository.count()).isEqualTo(20);
    }

    private AuthResponse registerUser(String email, String password, String fullName, Role role) {
        RegisterRequest req = new RegisterRequest(email, password, fullName, role);
        ResponseEntity<AuthResponse> response = restTemplate.postForEntity("/api/v1/auth/register", req, AuthResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    private Store saveStore(User owner, String name) {
        return storeRepository.save(new Store(
                UUID.randomUUID(),
                owner,
                name,
                "42 Clearance Way",
                new BigDecimal("12.971600"),
                new BigDecimal("77.594600"),
                LocalTime.of(22, 0),
                true,
                Instant.now()
        ));
    }

    private ClearanceListing saveListing(Store store, String itemName, int totalQty) {
        Instant now = Instant.now();
        return listingRepository.save(new ClearanceListing(
                UUID.randomUUID(),
                store,
                itemName,
                null,
                1000,
                500,
                totalQty,
                totalQty,
                now.minus(1, ChronoUnit.HOURS),
                now.plus(3, ChronoUnit.HOURS),
                ListingStatus.ACTIVE,
                now
        ));
    }
}
