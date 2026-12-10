package com.clearplate.clearance.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.clearplate.clearance.auth.RefreshTokenRepository;
import com.clearplate.clearance.auth.Role;
import com.clearplate.clearance.auth.User;
import com.clearplate.clearance.auth.UserRepository;
import com.clearplate.clearance.auth.dto.AuthResponse;
import com.clearplate.clearance.auth.dto.RegisterRequest;
import com.clearplate.clearance.listing.dto.CreateListingRequest;
import com.clearplate.clearance.listing.dto.ListingResponse;
import com.clearplate.clearance.store.Store;
import com.clearplate.clearance.store.StoreRepository;
import com.clearplate.clearance.store.dto.CreateStoreRequest;
import com.clearplate.clearance.store.dto.StoreResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class StoreAndListingIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private StoreRepository storeRepository;

    @Autowired
    private ClearanceListingRepository listingRepository;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void cleanDatabase() {
        listingRepository.deleteAll();
        storeRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void rbac_customerForbiddenOnStoreAndListingCreation_storeOwnerSucceeds() throws Exception {
        AuthResponse customer = registerUser("customer@clearplate.io", "CustPass123!", "Customer One", Role.CUSTOMER);
        AuthResponse owner = registerUser("owner@clearplate.io", "OwnerPass123!", "Owner One", Role.STORE_OWNER);

        CreateStoreRequest storeReq = new CreateStoreRequest(
                "Green Bowl Bakery",
                "12 MG Road, Bengaluru",
                new BigDecimal("12.971600"),
                new BigDecimal("77.594600"),
                LocalTime.of(22, 0)
        );

        // CUSTOMER forbidden on POST /api/v1/stores and GET /api/v1/stores/my
        mockMvc.perform(post("/api/v1/stores")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(storeReq)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));

        mockMvc.perform(get("/api/v1/stores/my")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken()))
                .andExpect(status().isForbidden());

        // Unauthenticated GET /api/v1/stores/my returns 401
        mockMvc.perform(get("/api/v1/stores/my"))
                .andExpect(status().isUnauthorized());

        // STORE_OWNER creates store -> 201
        MvcResult storeRes = mockMvc.perform(post("/api/v1/stores")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(storeReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name", is("Green Bowl Bakery")))
                .andReturn();

        StoreResponse store = objectMapper.readValue(storeRes.getResponse().getContentAsString(), StoreResponse.class);

        // Public GET /api/v1/stores/{storeId} works without auth
        mockMvc.perform(get("/api/v1/stores/{storeId}", store.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(store.id().toString())));

        // STORE_OWNER GET /api/v1/stores/my works
        mockMvc.perform(get("/api/v1/stores/my")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));

        Instant now = Instant.now();
        CreateListingRequest listingReq = new CreateListingRequest(
                "Sourdough Loaf",
                "Freshly baked morning batch",
                400,
                200,
                6,
                now,
                now.plus(2, ChronoUnit.HOURS)
        );

        // CUSTOMER forbidden on POST /api/v1/stores/{id}/listings -> 403
        mockMvc.perform(post("/api/v1/stores/{storeId}/listings", store.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customer.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(listingReq)))
                .andExpect(status().isForbidden());

        // STORE_OWNER succeeds -> 201
        mockMvc.perform(post("/api/v1/stores/{storeId}/listings", store.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(listingReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.itemName", is("Sourdough Loaf")))
                .andExpect(jsonPath("$.availableQty", is(6)))
                .andExpect(jsonPath("$.status", is("ACTIVE")));
    }

    @Test
    void ownershipIsolation_otherOwnerGets403OnAddAndCancelListing() throws Exception {
        AuthResponse ownerA = registerUser("owner-a@clearplate.io", "OwnerPass123!", "Owner A", Role.STORE_OWNER);
        AuthResponse ownerB = registerUser("owner-b@clearplate.io", "OwnerPass123!", "Owner B", Role.STORE_OWNER);

        StoreResponse storeA = createStoreViaApi(ownerA.accessToken(), "Owner A Bistro", "12.971600", "77.594600");

        Instant now = Instant.now();
        CreateListingRequest listingReq = new CreateListingRequest(
                "Pasta Bowl",
                null,
                800,
                400,
                5,
                now,
                now.plus(2, ChronoUnit.HOURS)
        );

        // Owner B cannot create listing on Owner A's store -> 403
        mockMvc.perform(post("/api/v1/stores/{storeId}/listings", storeA.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(listingReq)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));

        // Owner A creates listing
        MvcResult listingRes = mockMvc.perform(post("/api/v1/stores/{storeId}/listings", storeA.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(listingReq)))
                .andExpect(status().isCreated())
                .andReturn();
        ListingResponse listing = objectMapper.readValue(
                listingRes.getResponse().getContentAsString(), ListingResponse.class);

        // Owner B cannot cancel Owner A's listing -> 403
        mockMvc.perform(patch("/api/v1/listings/{listingId}/cancel", listing.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerB.accessToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));

        // Owner A can cancel -> 200 CANCELLED
        mockMvc.perform(patch("/api/v1/listings/{listingId}/cancel", listing.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerA.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELLED")));
    }

    @Test
    void nearbyGeoDiscovery_filtersActiveInStockUnexpiredStoresWithinRadiusSortedByDistance() throws Exception {
        AuthResponse ownerAuth = registerUser("geo-owner@clearplate.io", "OwnerPass123!", "Geo Owner", Role.STORE_OWNER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Instant now = Instant.now();

        // User query point: (12.971600, 77.594600)
        // Store 1 (~0.45 km north)
        Store nearStore = saveStore(owner, "Near Cafe", "12.975600", "77.594600", true);
        // Store 2 (~1.8 km east)
        Store midStore = saveStore(owner, "Mid Bakery", "12.971600", "77.611200", true);
        // Store 3 (~1.0 km south, INACTIVE)
        Store inactiveStore = saveStore(owner, "Closed Cafe", "12.962600", "77.594600", false);
        // Store 4 (~8.0 km away, outside 3 km radius)
        Store farStore = saveStore(owner, "Far Kitchen", "13.045000", "77.594600", true);

        // Expected INCLUDED:
        saveListing(nearStore, "Near Croissant", 400, 200, 4, 4, now.plus(2, ChronoUnit.HOURS), ListingStatus.ACTIVE);
        // Last 30 min -> effectivePrice = round(500 * 0.85) = 425
        saveListing(midStore, "Mid Sandwich", 1000, 500, 3, 2, now.plus(20, ChronoUnit.MINUTES), ListingStatus.ACTIVE);

        // Expected EXCLUDED:
        saveListing(nearStore, "Sold Out Muffin", 300, 150, 3, 0, now.plus(2, ChronoUnit.HOURS), ListingStatus.ACTIVE);
        saveListing(nearStore, "Expired Salad", 500, 250, 3, 2, now.minus(5, ChronoUnit.MINUTES), ListingStatus.ACTIVE);
        saveListing(nearStore, "Cancelled Bagel", 300, 150, 3, 3, now.plus(2, ChronoUnit.HOURS), ListingStatus.CANCELLED);
        saveListing(inactiveStore, "Inactive Store Item", 400, 200, 3, 3, now.plus(2, ChronoUnit.HOURS), ListingStatus.ACTIVE);
        saveListing(farStore, "Far Store Item", 400, 200, 3, 3, now.plus(2, ChronoUnit.HOURS), ListingStatus.ACTIVE);

        mockMvc.perform(get("/api/v1/listings/nearby")
                        .param("lat", "12.9716")
                        .param("lng", "77.5946")
                        .param("radiusKm", "3")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].storeName", is("Near Cafe")))
                .andExpect(jsonPath("$.content[0].itemName", is("Near Croissant")))
                .andExpect(jsonPath("$.content[0].effectivePriceCents", is(200)))
                .andExpect(jsonPath("$.content[1].storeName", is("Mid Bakery")))
                .andExpect(jsonPath("$.content[1].itemName", is("Mid Sandwich")))
                .andExpect(jsonPath("$.content[1].clearancePriceCents", is(500)))
                .andExpect(jsonPath("$.content[1].effectivePriceCents", is(425)));
    }

    @Test
    void nearbyGeoDiscovery_executesAtMostTwoSqlStatementsForTenListingsAcrossMultipleStores() throws Exception {
        AuthResponse ownerAuth = registerUser("n1-owner@clearplate.io", "OwnerPass123!", "N1 Owner", Role.STORE_OWNER);
        User owner = userRepository.findById(ownerAuth.user().id()).orElseThrow();
        Instant now = Instant.now();

        Store s1 = saveStore(owner, "Store 1", "12.972000", "77.595000", true);
        Store s2 = saveStore(owner, "Store 2", "12.973000", "77.596000", true);
        Store s3 = saveStore(owner, "Store 3", "12.974000", "77.597000", true);
        Store s4 = saveStore(owner, "Store 4", "12.975000", "77.598000", true);
        Store[] stores = {s1, s2, s3, s4};

        for (int i = 0; i < 10; i++) {
            saveListing(
                    stores[i % stores.length],
                    "Clearance Item " + i,
                    500,
                    250,
                    5,
                    5,
                    now.plus(2, ChronoUnit.HOURS),
                    ListingStatus.ACTIVE
            );
        }

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();

        mockMvc.perform(get("/api/v1/listings/nearby")
                        .param("lat", "12.9716")
                        .param("lng", "77.5946")
                        .param("radiusKm", "3")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(10)));

        long statementCount = stats.getPrepareStatementCount();
        assertThat(statementCount).isBetween(1L, 2L);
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

    private StoreResponse createStoreViaApi(String accessToken, String name, String lat, String lng) throws Exception {
        CreateStoreRequest req = new CreateStoreRequest(
                name,
                "100 High Street",
                new BigDecimal(lat),
                new BigDecimal(lng),
                LocalTime.of(22, 0)
        );
        MvcResult result = mockMvc.perform(post("/api/v1/stores")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(), StoreResponse.class);
    }

    private Store saveStore(User owner, String name, String lat, String lng, boolean active) {
        return storeRepository.save(new Store(
                UUID.randomUUID(),
                owner,
                name,
                "Address for " + name,
                new BigDecimal(lat),
                new BigDecimal(lng),
                LocalTime.of(22, 0),
                active,
                Instant.now()
        ));
    }

    private ClearanceListing saveListing(
            Store store,
            String itemName,
            int originalPriceCents,
            int clearancePriceCents,
            int totalQty,
            int availableQty,
            Instant pickupEnd,
            ListingStatus status
    ) {
        return listingRepository.save(new ClearanceListing(
                UUID.randomUUID(),
                store,
                itemName,
                null,
                originalPriceCents,
                clearancePriceCents,
                totalQty,
                availableQty,
                Instant.now().minus(1, ChronoUnit.HOURS),
                pickupEnd,
                status,
                Instant.now()
        ));
    }
}
