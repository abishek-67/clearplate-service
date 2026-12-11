package com.clearplate.clearance.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import com.clearplate.clearance.order.dto.RedeemOrderRequest;
import com.clearplate.clearance.store.Store;
import com.clearplate.clearance.store.StoreRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class OrderLifecycleIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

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
    private OrderExpirySweeper orderExpirySweeper;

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
    void idempotency_sameKeyReplaysOrderOnce_differentPayloadReturns409() throws Exception {
        AuthResponse ownerAuth = registerUser("idem-owner@clearplate.io", "OwnerPass123!", "Idem Owner", Role.STORE_OWNER);
        AuthResponse customerAuth = registerUser("idem-cust@clearplate.io", "CustPass123!", "Idem Cust", Role.CUSTOMER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Store store = saveStore(owner, "Idem Bistro");
        ClearanceListing listing = saveListing(store, "Tiramisu Box", 5);

        CreateOrderRequest request = new CreateOrderRequest(List.of(new OrderItemRequest(listing.getId(), 1)));
        String idempotencyKey = "idem-req-001";

        MvcResult firstResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAuth.accessToken())
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("RESERVED")))
                .andReturn();

        OrderResponse firstOrder = objectMapper.readValue(
                firstResult.getResponse().getContentAsString(), OrderResponse.class);

        // Retry with same Idempotency-Key & payload -> returns exact same orderId, decrements stock once
        MvcResult secondResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAuth.accessToken())
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn();

        OrderResponse secondOrder = objectMapper.readValue(
                secondResult.getResponse().getContentAsString(), OrderResponse.class);
        assertThat(secondOrder.id()).isEqualTo(firstOrder.id());

        ClearanceListing afterRetry = listingRepository.findById(listing.getId()).orElseThrow();
        assertThat(afterRetry.getAvailableQty()).isEqualTo(4);
        assertThat(orderRepository.count()).isEqualTo(1);

        // Same key with different payload -> 409 Conflict
        CreateOrderRequest mutatedRequest = new CreateOrderRequest(List.of(new OrderItemRequest(listing.getId(), 2)));
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAuth.accessToken())
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(mutatedRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode", is("IDEMPOTENCY_KEY_CONFLICT")));

        assertThat(listingRepository.findById(listing.getId()).orElseThrow().getAvailableQty()).isEqualTo(4);
    }

    @Test
    void fullLifecycleAndRbac_reserveConfirmRedeem_andWrongOtpOrNonOwnerRejected() throws Exception {
        AuthResponse ownerA = registerUser("lc-owner-a@clearplate.io", "OwnerPass123!", "Owner A", Role.STORE_OWNER);
        AuthResponse ownerB = registerUser("lc-owner-b@clearplate.io", "OwnerPass123!", "Owner B", Role.STORE_OWNER);
        AuthResponse customer = registerUser("lc-cust@clearplate.io", "CustPass123!", "Cust", Role.CUSTOMER);

        User ownerEntity = userRepository.findById(ownerA.user().id()).orElseThrow();
        Store store = saveStore(ownerEntity, "Lifecycle Kitchen");
        ClearanceListing listing = saveListing(store, "Sushi Platter", 4);

        CreateOrderRequest createReq = new CreateOrderRequest(List.of(new OrderItemRequest(listing.getId(), 2)));

        // Store owner cannot place customer order -> 403
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.accessToken())
                        .header("Idempotency-Key", "owner-order-attempt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createReq)))
                .andExpect(status().isForbidden());

        // Customer reserves -> 201 RESERVED
        MvcResult reserveRes = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "lc-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("RESERVED")))
                .andExpect(jsonPath("$.totalCents", is(1000)))
                .andReturn();

        OrderResponse reserved = objectMapper.readValue(
                reserveRes.getResponse().getContentAsString(), OrderResponse.class);
        assertThat(reserved.pickupOtp()).isNull();

        // Confirm -> 200 CONFIRMED with 6-digit OTP
        MvcResult confirmRes = mockMvc.perform(post("/api/v1/orders/{orderId}/confirm", reserved.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CONFIRMED")))
                .andExpect(jsonPath("$.pickupOtp", notNullValue()))
                .andReturn();

        OrderResponse confirmed = objectMapper.readValue(
                confirmRes.getResponse().getContentAsString(), OrderResponse.class);
        assertThat(confirmed.pickupOtp()).matches("^\\d{6}$");

        // Customer cannot cancel an already CONFIRMED order -> 409
        mockMvc.perform(delete("/api/v1/orders/{orderId}", reserved.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken()))
                .andExpect(status().isConflict());

        // Wrong OTP -> 400
        String wrongOtp = confirmed.pickupOtp().equals("000000") ? "999999" : "000000";
        mockMvc.perform(post("/api/v1/orders/{orderId}/redeem", reserved.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new RedeemOrderRequest(wrongOtp))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("INVALID_PICKUP_OTP")));

        // Non-owner Store Owner B -> 403
        mockMvc.perform(post("/api/v1/orders/{orderId}/redeem", reserved.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new RedeemOrderRequest(confirmed.pickupOtp()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));

        // Correct Store Owner A with valid OTP -> 200 PICKED_UP
        mockMvc.perform(post("/api/v1/orders/{orderId}/redeem", reserved.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new RedeemOrderRequest(confirmed.pickupOtp()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("PICKED_UP")));

        // Paginated GET /api/v1/orders/my returns order cleanly
        mockMvc.perform(get("/api/v1/orders/my")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].status", is("PICKED_UP")))
                .andExpect(jsonPath("$.content[0].items", hasSize(1)));
    }

    @Test
    void holdExpirySweeper_expiresStaleOrderRestoresStockAndReactivatesSoldOutListing() throws Exception {
        AuthResponse ownerAuth = registerUser("exp-owner@clearplate.io", "OwnerPass123!", "Exp Owner", Role.STORE_OWNER);
        AuthResponse customerAuth = registerUser("exp-cust@clearplate.io", "CustPass123!", "Exp Cust", Role.CUSTOMER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Store store = saveStore(owner, "Expiry Cafe");
        ClearanceListing listing = saveListing(store, "Last 3 Bagels", 3);

        // Reserve all 3 units -> listing becomes SOLD_OUT (availableQty == 0)
        CreateOrderRequest request = new CreateOrderRequest(List.of(new OrderItemRequest(listing.getId(), 3)));
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAuth.accessToken())
                        .header("Idempotency-Key", "exp-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn();

        OrderResponse order = objectMapper.readValue(result.getResponse().getContentAsString(), OrderResponse.class);
        ClearanceListing soldOut = listingRepository.findById(listing.getId()).orElseThrow();
        assertThat(soldOut.getAvailableQty()).isZero();
        assertThat(soldOut.getStatus()).isEqualTo(ListingStatus.SOLD_OUT);

        // Backdate expires_at into the past
        jdbcTemplate.update("UPDATE orders SET expires_at = NOW() - INTERVAL '10 minutes' WHERE id = ?", order.id());

        int expiredCount = orderExpirySweeper.expireStaleOrders();
        assertThat(expiredCount).isEqualTo(1);

        Order expiredOrder = orderRepository.findById(order.id()).orElseThrow();
        assertThat(expiredOrder.getStatus()).isEqualTo(OrderStatus.EXPIRED);

        ClearanceListing restoredListing = listingRepository.findById(listing.getId()).orElseThrow();
        assertThat(restoredListing.getAvailableQty()).isEqualTo(3);
        assertThat(restoredListing.getStatus()).isEqualTo(ListingStatus.ACTIVE);
    }

    @Test
    void cancelReservedOrder_restoresStockAndFlipsSoldOutBackToActive() throws Exception {
        AuthResponse ownerAuth = registerUser("can-owner@clearplate.io", "OwnerPass123!", "Can Owner", Role.STORE_OWNER);
        AuthResponse customerAuth = registerUser("can-cust@clearplate.io", "CustPass123!", "Can Cust", Role.CUSTOMER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Store store = saveStore(owner, "Cancel Bakery");
        ClearanceListing listing = saveListing(store, "Brioche Pack", 2);

        CreateOrderRequest request = new CreateOrderRequest(List.of(new OrderItemRequest(listing.getId(), 2)));
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAuth.accessToken())
                        .header("Idempotency-Key", "cancel-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn();
        OrderResponse order = objectMapper.readValue(result.getResponse().getContentAsString(), OrderResponse.class);

        mockMvc.perform(delete("/api/v1/orders/{orderId}", order.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerAuth.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELLED")));

        ClearanceListing restored = listingRepository.findById(listing.getId()).orElseThrow();
        assertThat(restored.getAvailableQty()).isEqualTo(2);
        assertThat(restored.getStatus()).isEqualTo(ListingStatus.ACTIVE);
    }

    private AuthResponse registerUser(String email, String password, String fullName, Role role) throws Exception {
        RegisterRequest req = new RegisterRequest(email, password, fullName, role);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(), AuthResponse.class);
    }

    private Store saveStore(User owner, String name) {
        return storeRepository.save(new Store(
                UUID.randomUUID(),
                owner,
                name,
                "10 Market Road",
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
