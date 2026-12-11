package com.clearplate.clearance.common.ratelimit;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.clearplate.clearance.BaseIntegrationTest;
import com.clearplate.clearance.auth.RefreshTokenRepository;
import com.clearplate.clearance.auth.Role;
import com.clearplate.clearance.auth.UserRepository;
import com.clearplate.clearance.auth.dto.AuthResponse;
import com.clearplate.clearance.auth.dto.RegisterRequest;
import com.clearplate.clearance.listing.ClearanceListingRepository;
import com.clearplate.clearance.listing.dto.CreateListingRequest;
import com.clearplate.clearance.listing.dto.ListingResponse;
import com.clearplate.clearance.order.IdempotencyKeyRepository;
import com.clearplate.clearance.order.OrderRepository;
import com.clearplate.clearance.order.dto.CreateOrderRequest;
import com.clearplate.clearance.order.dto.OrderItemRequest;
import com.clearplate.clearance.outbox.OutboxEventRepository;
import com.clearplate.clearance.store.StoreRepository;
import com.clearplate.clearance.store.dto.CreateStoreRequest;
import com.clearplate.clearance.store.dto.StoreResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.rate-limit.enabled=true",
                "app.rate-limit.orders-limit=2",
                "app.rate-limit.orders-window-seconds=60"
        }
)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RateLimitIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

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

    @BeforeEach
    void cleanState() {
        resetState();
    }

    @Test
    void ordersEndpoint_returns429WithRetryAfterAndProblemDetailWhenLimitExceeded() throws Exception {
        AuthResponse owner = registerUser("rl-owner@clearplate.io", "OwnerPass123!", "RL Owner", Role.STORE_OWNER);
        AuthResponse customer = registerUser("rl-cust@clearplate.io", "CustPass123!", "RL Cust", Role.CUSTOMER);

        MvcResult storeRes = mockMvc.perform(post("/api/v1/stores")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateStoreRequest(
                                "RL Store", "10 Road", new BigDecimal("12.97"), new BigDecimal("77.59"), LocalTime.of(22, 0)))))
                .andExpect(status().isCreated())
                .andReturn();
        StoreResponse store = objectMapper.readValue(storeRes.getResponse().getContentAsString(), StoreResponse.class);

        Instant now = Instant.now();
        MvcResult listingRes = mockMvc.perform(post("/api/v1/stores/{storeId}/listings", store.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateListingRequest(
                                "RL Item", null, 500, 250, 10, now.minus(1, ChronoUnit.HOURS), now.plus(3, ChronoUnit.HOURS)))))
                .andExpect(status().isCreated())
                .andReturn();
        ListingResponse listing = objectMapper.readValue(listingRes.getResponse().getContentAsString(), ListingResponse.class);

        CreateOrderRequest orderReq = new CreateOrderRequest(List.of(new OrderItemRequest(listing.id(), 1)));

        // First 2 requests succeed (201)
        for (int i = 1; i <= 2; i++) {
            mockMvc.perform(post("/api/v1/orders")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                            .header("Idempotency-Key", "rl-key-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(orderReq)))
                    .andExpect(status().isCreated());
        }

        // 3rd request exceeds orders-limit=2 -> 429 Too Many Requests + Retry-After + ProblemDetail
        mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .header("Idempotency-Key", "rl-key-3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(orderReq)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode", is("RATE_LIMIT_EXCEEDED")))
                .andExpect(jsonPath("$.timestamp", notNullValue()));
    }

    private AuthResponse registerUser(String email, String password, String fullName, Role role) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new RegisterRequest(email, password, fullName, role))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), AuthResponse.class);
    }
}
