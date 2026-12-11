package com.clearplate.clearance.order;

import com.clearplate.clearance.auth.User;
import com.clearplate.clearance.auth.UserRepository;
import com.clearplate.clearance.common.exception.BadRequestException;
import com.clearplate.clearance.common.exception.ConflictException;
import com.clearplate.clearance.common.exception.ResourceNotFoundException;
import com.clearplate.clearance.common.exception.UnauthorizedException;
import com.clearplate.clearance.listing.ClearanceListing;
import com.clearplate.clearance.listing.ClearanceListingRepository;
import com.clearplate.clearance.listing.DynamicPricingService;
import com.clearplate.clearance.listing.ListingStatus;
import com.clearplate.clearance.order.dto.CreateOrderRequest;
import com.clearplate.clearance.order.dto.OrderItemRequest;
import com.clearplate.clearance.order.dto.OrderResponse;
import com.clearplate.clearance.order.dto.RedeemOrderRequest;
import com.clearplate.clearance.store.Store;
import com.clearplate.clearance.store.StoreRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@EnableConfigurationProperties(OrderProperties.class)
public class OrderService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final OrderRepository orderRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final ClearanceListingRepository listingRepository;
    private final StoreRepository storeRepository;
    private final UserRepository userRepository;
    private final DynamicPricingService dynamicPricingService;
    private final OrderProperties orderProperties;
    private final ObjectMapper objectMapper;

    public OrderService(
            OrderRepository orderRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            ClearanceListingRepository listingRepository,
            StoreRepository storeRepository,
            UserRepository userRepository,
            DynamicPricingService dynamicPricingService,
            OrderProperties orderProperties,
            ObjectMapper objectMapper
    ) {
        this.orderRepository = orderRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.listingRepository = listingRepository;
        this.storeRepository = storeRepository;
        this.userRepository = userRepository;
        this.dynamicPricingService = dynamicPricingService;
        this.orderProperties = orderProperties;
        this.objectMapper = objectMapper;
    }

    public record CreateOrderResult(int statusCode, OrderResponse response) {
    }

    @Transactional
    public CreateOrderResult createOrder(UUID userId, String rawIdempotencyKey, CreateOrderRequest request) {
        String idempotencyKey = validateIdempotencyKey(rawIdempotencyKey);
        String requestHash = hashRequest(request);

        var existingKey = idempotencyKeyRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existingKey.isPresent()) {
            IdempotencyKey saved = existingKey.get();
            if (!saved.getRequestHash().equals(requestHash)) {
                throw new ConflictException(
                        "IDEMPOTENCY_KEY_CONFLICT",
                        "Idempotency-Key was already used with a different request payload"
                );
            }
            return new CreateOrderResult(saved.getResponseStatus(), deserializeResponse(saved.getResponseBody()));
        }

        Map<UUID, Integer> requestedQuantities = extractUniqueQuantities(request.items());
        List<UUID> sortedListingIds = requestedQuantities.keySet().stream()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();

        // Acquire PESSIMISTIC_WRITE locks in deterministic ascending listing ID order
        List<ClearanceListing> lockedListings = listingRepository.findAllByIdInForUpdate(sortedListingIds);
        if (lockedListings.size() != sortedListingIds.size()) {
            throw new ResourceNotFoundException("LISTING_NOT_FOUND", "One or more listings were not found");
        }

        Set<UUID> storeIds = lockedListings.stream()
                .map(listing -> listing.getStore().getId())
                .collect(Collectors.toSet());
        if (storeIds.size() != 1) {
            throw new BadRequestException("MIXED_STORE_ORDER", "All items in an order must belong to the same store");
        }

        UUID storeId = storeIds.iterator().next();
        Store store = storeRepository.findActiveByIdWithOwner(storeId)
                .orElseThrow(() -> new BadRequestException("STORE_INACTIVE", "Store is not active"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UnauthorizedException("USER_NOT_FOUND", "Authenticated user not found"));

        Instant now = Instant.now();
        int totalCents = 0;
        Order order = new Order(
                UUID.randomUUID(),
                user,
                store,
                OrderStatus.RESERVED,
                0,
                null,
                now.plus(orderProperties.holdTtlMinutes(), ChronoUnit.MINUTES),
                now,
                now
        );

        Map<UUID, ClearanceListing> listingsById = lockedListings.stream()
                .collect(Collectors.toMap(ClearanceListing::getId, Function.identity()));

        for (UUID listingId : sortedListingIds) {
            ClearanceListing listing = listingsById.get(listingId);
            int requestedQty = requestedQuantities.get(listingId);

            validateListingAvailable(listing, requestedQty, now);
            listing.decrementStock(requestedQty);

            int unitPriceCents = dynamicPricingService.computeEffectivePriceCents(
                    listing.getOriginalPriceCents(),
                    listing.getClearancePriceCents(),
                    listing.getPickupEnd(),
                    now
            );
            totalCents = Math.addExact(totalCents, Math.multiplyExact(unitPriceCents, requestedQty));

            order.addItem(new OrderItem(UUID.randomUUID(), listing, requestedQty, unitPriceCents));
        }

        Order finalizedOrder = new Order(
                order.getId(),
                user,
                store,
                OrderStatus.RESERVED,
                totalCents,
                null,
                order.getExpiresAt(),
                now,
                now
        );
        for (OrderItem item : order.getItems()) {
            finalizedOrder.addItem(new OrderItem(
                    item.getId(),
                    item.getListing(),
                    item.getQuantity(),
                    item.getLockedUnitPriceCents()
            ));
        }

        Order savedOrder = orderRepository.save(finalizedOrder);
        OrderResponse response = OrderResponse.from(savedOrder);

        IdempotencyKey idempotencyRecord = new IdempotencyKey(
                UUID.randomUUID(),
                user,
                idempotencyKey,
                requestHash,
                HttpStatus.CREATED.value(),
                serializeResponse(response),
                now
        );
        idempotencyKeyRepository.save(idempotencyRecord);

        return new CreateOrderResult(HttpStatus.CREATED.value(), response);
    }

    @Transactional
    public OrderResponse confirmOrder(UUID customerId, UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        if (!order.getUser().getId().equals(customerId)) {
            throw new AccessDeniedException("You do not own this order");
        }
        if (order.getStatus() != OrderStatus.RESERVED) {
            throw new ConflictException(
                    "INVALID_ORDER_STATE",
                    "Order cannot be confirmed in status: " + order.getStatus()
            );
        }
        if (!order.getExpiresAt().isAfter(Instant.now())) {
            throw new ConflictException("ORDER_HOLD_EXPIRED", "Order reservation hold has expired");
        }

        order.setStatus(OrderStatus.CONFIRMED);
        order.setPickupOtp(generateSixDigitOtp());
        Order saved = orderRepository.save(order);
        return OrderResponse.from(saved);
    }

    @Transactional
    public OrderResponse redeemOrder(UUID ownerId, UUID orderId, RedeemOrderRequest request) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        if (!order.getStore().getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("You do not own this order's store");
        }
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            throw new ConflictException(
                    "INVALID_ORDER_STATE",
                    "Order cannot be redeemed in status: " + order.getStatus()
            );
        }
        if (!Objects.equals(order.getPickupOtp(), request.pickupOtp().trim())) {
            throw new BadRequestException("INVALID_PICKUP_OTP", "Invalid pickup OTP");
        }

        order.setStatus(OrderStatus.PICKED_UP);
        Order saved = orderRepository.save(order);
        return OrderResponse.from(saved);
    }

    @Transactional
    public OrderResponse cancelOrder(UUID customerId, UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        if (!order.getUser().getId().equals(customerId)) {
            throw new AccessDeniedException("You do not own this order");
        }
        if (order.getStatus() != OrderStatus.RESERVED) {
            throw new ConflictException(
                    "INVALID_ORDER_STATE",
                    "Only RESERVED orders can be cancelled"
            );
        }

        restoreStockForOrders(List.of(order), Instant.now());
        order.setStatus(OrderStatus.CANCELLED);
        Order saved = orderRepository.save(order);
        return OrderResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public Page<OrderResponse> getMyOrders(UUID customerId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("INVALID_PAGINATION", "page must be >= 0 and size between 1 and 100");
        }

        Page<UUID> orderIdPage = orderRepository.findOrderIdsByUserId(customerId, PageRequest.of(page, size));
        if (orderIdPage.isEmpty()) {
            return Page.empty(orderIdPage.getPageable());
        }

        List<Order> fetchedOrders = orderRepository.findAllWithItemsByIdIn(orderIdPage.getContent());
        Map<UUID, Order> ordersById = fetchedOrders.stream()
                .collect(Collectors.toMap(Order::getId, Function.identity()));

        List<OrderResponse> responses = orderIdPage.getContent().stream()
                .map(ordersById::get)
                .filter(Objects::nonNull)
                .map(OrderResponse::from)
                .toList();

        return new PageImpl<>(responses, orderIdPage.getPageable(), orderIdPage.getTotalElements());
    }

    @Transactional
    public int expireStaleOrders() {
        List<Order> expiredOrders = orderRepository.findExpiredReservedOrdersForUpdate(orderProperties.expiryBatchSize());
        if (expiredOrders.isEmpty()) {
            return 0;
        }

        Instant now = Instant.now();
        restoreStockForOrders(expiredOrders, now);

        for (Order order : expiredOrders) {
            order.setStatus(OrderStatus.EXPIRED);
        }
        orderRepository.saveAll(expiredOrders);
        return expiredOrders.size();
    }

    private void restoreStockForOrders(List<Order> orders, Instant now) {
        Map<UUID, Integer> qtyByListingId = new HashMap<>();
        for (Order order : orders) {
            for (OrderItem item : order.getItems()) {
                qtyByListingId.merge(item.getListing().getId(), item.getQuantity(), Integer::sum);
            }
        }
        if (qtyByListingId.isEmpty()) {
            return;
        }

        List<UUID> sortedIds = qtyByListingId.keySet().stream()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        List<ClearanceListing> listings = listingRepository.findAllByIdInForUpdate(sortedIds);

        for (ClearanceListing listing : listings) {
            listing.restoreStock(qtyByListingId.getOrDefault(listing.getId(), 0), now);
        }
    }

    private static void validateListingAvailable(ClearanceListing listing, int requestedQty, Instant now) {
        if (listing.getStatus() == ListingStatus.SOLD_OUT || listing.getAvailableQty() < requestedQty) {
            throw new ConflictException(
                    "INSUFFICIENT_STOCK",
                    "Insufficient stock for listing: " + listing.getId()
            );
        }
        if (listing.getStatus() != ListingStatus.ACTIVE || !listing.getPickupEnd().isAfter(now)) {
            throw new ConflictException(
                    "LISTING_UNAVAILABLE",
                    "Listing is no longer active for pickup: " + listing.getId()
            );
        }
    }

    private static Map<UUID, Integer> extractUniqueQuantities(List<OrderItemRequest> items) {
        Set<UUID> seen = new HashSet<>();
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        for (OrderItemRequest item : items) {
            if (!seen.add(item.listingId())) {
                throw new BadRequestException(
                        "DUPLICATE_LISTING_ID",
                        "Duplicate listingId in order request: " + item.listingId()
                );
            }
            quantities.put(item.listingId(), item.quantity());
        }
        return quantities;
    }

    private static String validateIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank() || rawKey.length() > 128) {
            throw new BadRequestException(
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key header must be non-blank and at most 128 characters"
            );
        }
        return rawKey.trim();
    }

    private static String hashRequest(CreateOrderRequest request) {
        String canonical = request.items().stream()
                .sorted(Comparator.comparing(item -> item.listingId().toString()))
                .map(item -> item.listingId() + ":" + item.quantity())
                .collect(Collectors.joining("|"));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private String serializeResponse(OrderResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize OrderResponse for idempotency record", ex);
        }
    }

    private OrderResponse deserializeResponse(String responseBody) {
        try {
            return objectMapper.readValue(responseBody, OrderResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize stored idempotency OrderResponse", ex);
        }
    }

    private static String generateSixDigitOtp() {
        return String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
    }
}
