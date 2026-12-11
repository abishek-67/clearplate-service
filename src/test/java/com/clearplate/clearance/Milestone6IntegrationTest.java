package com.clearplate.clearance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.clearplate.clearance.auth.RefreshTokenRepository;
import com.clearplate.clearance.auth.Role;
import com.clearplate.clearance.auth.UserRepository;
import com.clearplate.clearance.auth.dto.AuthResponse;
import com.clearplate.clearance.auth.dto.RegisterRequest;
import com.clearplate.clearance.listing.ClearanceListing;
import com.clearplate.clearance.listing.ClearanceListingRepository;
import com.clearplate.clearance.listing.ListingStatus;
import com.clearplate.clearance.listing.dto.CreateListingRequest;
import com.clearplate.clearance.listing.dto.ListingResponse;
import com.clearplate.clearance.order.IdempotencyKeyRepository;
import com.clearplate.clearance.order.OrderRepository;
import com.clearplate.clearance.order.dto.CreateOrderRequest;
import com.clearplate.clearance.order.dto.OrderItemRequest;
import com.clearplate.clearance.order.dto.OrderResponse;
import com.clearplate.clearance.outbox.KafkaTopicsConfig;
import com.clearplate.clearance.outbox.NotificationEventConsumer;
import com.clearplate.clearance.outbox.OutboxEvent;
import com.clearplate.clearance.outbox.OutboxEventRepository;
import com.clearplate.clearance.outbox.OutboxService;
import com.clearplate.clearance.outbox.OutboxStatus;
import com.clearplate.clearance.store.StoreRepository;
import com.clearplate.clearance.store.dto.CreateStoreRequest;
import com.clearplate.clearance.store.dto.StoreResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class Milestone6IntegrationTest extends BaseIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private NotificationEventConsumer notificationEventConsumer;

    @BeforeEach
    void cleanState() {
        notificationEventConsumer.clearDeliveredNotifications();
        resetState();
    }

    @Test
    void redisLuaGate_fastRejectsOutOfStockAndCompensatesOnRollback() throws Exception {
        AuthResponse owner = registerUser("lua-owner@clearplate.io", "OwnerPass123!", "Lua Owner", Role.STORE_OWNER);
        AuthResponse customer = registerUser("lua-cust@clearplate.io", "CustPass123!", "Lua Cust", Role.CUSTOMER);
        StoreResponse store = createStore(owner.accessToken(), "Lua Bakery");
        ListingResponse listingA = createListing(owner.accessToken(), store.id(), "Lua Bagel", 2);
        ListingResponse listingB = createListing(owner.accessToken(), store.id(), "Lua Croissant", 3);

        // Seeded in Redis on creation
        assertThat(redisTemplate.opsForValue().get("listing:stock:" + listingA.id())).isEqualTo("2");
        assertThat(redisTemplate.opsForValue().get("listing:stock:" + listingB.id())).isEqualTo("3");

        // Reserve 2 units of listingA -> succeeds (201) and drops Redis stock to 0
        CreateOrderRequest reserveAllA = new CreateOrderRequest(List.of(new OrderItemRequest(listingA.id(), 2)));
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "lua-reserve-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reserveAllA)))
                .andExpect(status().isCreated());

        assertThat(redisTemplate.opsForValue().get("listing:stock:" + listingA.id())).isEqualTo("0");
        ClearanceListing dbListingA = listingRepository.findById(listingA.id()).orElseThrow();
        assertThat(dbListingA.getAvailableQty()).isZero();
        assertThat(dbListingA.getStatus()).isEqualTo(ListingStatus.SOLD_OUT);

        // Next reservation request is fast-rejected with 409 INSUFFICIENT_STOCK by Redis Lua
        CreateOrderRequest extraReq = new CreateOrderRequest(List.of(new OrderItemRequest(listingA.id(), 1)));
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "lua-reserve-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(extraReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode", is("INSUFFICIENT_STOCK")));

        // Verify Redis compensation on DB rollback:
        // Force listingB DB row to CANCELLED behind Redis's back while Redis still thinks stock == 3,
        // so Lua decrements 3 -> 2, DB throws ConflictException & rolls back, and compensation restores 2 -> 3.
        jdbcTemplate.update("UPDATE clearance_listings SET status = 'CANCELLED' WHERE id = ?", listingB.id());
        CreateOrderRequest rollbackReq = new CreateOrderRequest(List.of(new OrderItemRequest(listingB.id(), 1)));
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "lua-rollback-comp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(rollbackReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode", is("LISTING_UNAVAILABLE")));

        assertThat(redisTemplate.opsForValue().get("listing:stock:" + listingB.id())).isEqualTo("3");
    }

    @Test
    void sseStream_receivesLiveStockEventViaRedisPubSubAfterReservationCommits() throws Exception {
        AuthResponse owner = registerUser("sse-owner@clearplate.io", "OwnerPass123!", "SSE Owner", Role.STORE_OWNER);
        AuthResponse customer = registerUser("sse-cust@clearplate.io", "CustPass123!", "SSE Cust", Role.CUSTOMER);
        StoreResponse store = createStore(owner.accessToken(), "SSE Cafe");
        ListingResponse listing = createListing(owner.accessToken(), store.id(), "Live Soup Bowl", 4);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        HttpRequest sseRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/stores/" + store.id() + "/listings/stream"))
                .header("Accept", "text/event-stream")
                .GET()
                .build();

        HttpResponse<InputStream> sseResponse = client.send(sseRequest, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(sseResponse.statusCode()).isEqualTo(200);

        CompletableFuture<String> stockEventFuture = CompletableFuture.supplyAsync(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(sseResponse.body(), StandardCharsets.UTF_8))) {
                StringBuilder captured = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    captured.append(line).append("\n");
                    if (line.contains("\"listingId\"") && line.contains(listing.id().toString())) {
                        return captured.toString();
                    }
                }
                return captured.toString();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        // Give SSE subscription a brief moment to register before reserving
        Thread.sleep(200);

        CreateOrderRequest orderReq = new CreateOrderRequest(List.of(new OrderItemRequest(listing.id(), 1)));
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "sse-reserve-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(orderReq)))
                .andExpect(status().isCreated());

        String receivedSsePayload = stockEventFuture.get(10, TimeUnit.SECONDS);
        assertThat(receivedSsePayload).contains("stock-update");
        assertThat(receivedSsePayload).contains(listing.id().toString());
        assertThat(receivedSsePayload).contains("\"availableQty\":3");

        sseResponse.body().close();
    }

    @Test
    void transactionalOutbox_publishesOrderConfirmedToKafkaAndConsumerDeliversIt() throws Exception {
        AuthResponse owner = registerUser("kafka-owner@clearplate.io", "OwnerPass123!", "Kafka Owner", Role.STORE_OWNER);
        AuthResponse customer = registerUser("kafka-cust@clearplate.io", "CustPass123!", "Kafka Cust", Role.CUSTOMER);
        StoreResponse store = createStore(owner.accessToken(), "Kafka Kitchen");
        ListingResponse listing = createListing(owner.accessToken(), store.id(), "Kafka Bento", 5);

        CreateOrderRequest orderReq = new CreateOrderRequest(List.of(new OrderItemRequest(listing.id(), 1)));
        MvcResult reserveRes = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "kafka-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(orderReq)))
                .andExpect(status().isCreated())
                .andReturn();
        OrderResponse reserved = objectMapper.readValue(
                reserveRes.getResponse().getContentAsString(), OrderResponse.class);

        mockMvc.perform(post("/api/v1/orders/{orderId}/confirm", reserved.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CONFIRMED")));

        // OutboxPoller publishes to Kafka, marks outbox event PROCESSED, and consumer delivers it
        Awaitility.await()
                .atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> {
                    OutboxEvent event = outboxEventRepository
                            .findByAggregateIdAndEventType(reserved.id(), OutboxService.EVENT_ORDER_CONFIRMED)
                            .orElseThrow();
                    assertThat(event.getStatus()).isEqualTo(OutboxStatus.PROCESSED);
                    assertThat(event.getProcessedAt()).isNotNull();

                    assertThat(notificationEventConsumer.getDeliveredNotifications())
                            .anySatisfy(delivered -> {
                                assertThat(delivered.topic()).isEqualTo(KafkaTopicsConfig.TOPIC_ORDERS_CONFIRMED);
                                assertThat(delivered.key()).isEqualTo(reserved.id().toString());
                                assertThat(delivered.payload()).contains(reserved.id().toString());
                            });
                });
    }

    private AuthResponse registerUser(String email, String password, String fullName, Role role) throws Exception {
        RegisterRequest req = new RegisterRequest(email, password, fullName, role);
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), AuthResponse.class);
    }

    private StoreResponse createStore(String token, String name) throws Exception {
        CreateStoreRequest req = new CreateStoreRequest(
                name,
                "123 Tech Park",
                new BigDecimal("12.971600"),
                new BigDecimal("77.594600"),
                LocalTime.of(22, 0)
        );
        MvcResult res = mockMvc.perform(post("/api/v1/stores")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), StoreResponse.class);
    }

    private ListingResponse createListing(String token, java.util.UUID storeId, String itemName, int totalQty)
            throws Exception {
        Instant now = Instant.now();
        CreateListingRequest req = new CreateListingRequest(
                itemName,
                "Milestone 6 test listing",
                1000,
                500,
                totalQty,
                now.minus(30, ChronoUnit.MINUTES),
                now.plus(3, ChronoUnit.HOURS)
        );
        MvcResult res = mockMvc.perform(post("/api/v1/stores/{storeId}/listings", storeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), ListingResponse.class);
    }
}
