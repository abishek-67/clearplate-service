package com.clearplate.clearance.listing;

import com.clearplate.clearance.common.exception.BadRequestException;
import com.clearplate.clearance.common.exception.ResourceNotFoundException;
import com.clearplate.clearance.listing.dto.CreateListingRequest;
import com.clearplate.clearance.listing.dto.ListingResponse;
import com.clearplate.clearance.listing.dto.NearbyListingResponse;
import com.clearplate.clearance.listing.dto.StockUpdateEvent;
import com.clearplate.clearance.outbox.OutboxService;
import com.clearplate.clearance.store.Store;
import com.clearplate.clearance.store.StoreRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ListingService {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private final ClearanceListingRepository listingRepository;
    private final StoreRepository storeRepository;
    private final DynamicPricingService dynamicPricingService;
    private final StockCacheService stockCacheService;
    private final NearbyCacheService nearbyCacheService;
    private final StockUpdatePublisher stockUpdatePublisher;
    private final OutboxService outboxService;

    public ListingService(
            ClearanceListingRepository listingRepository,
            StoreRepository storeRepository,
            DynamicPricingService dynamicPricingService,
            StockCacheService stockCacheService,
            NearbyCacheService nearbyCacheService,
            StockUpdatePublisher stockUpdatePublisher,
            OutboxService outboxService
    ) {
        this.listingRepository = listingRepository;
        this.storeRepository = storeRepository;
        this.dynamicPricingService = dynamicPricingService;
        this.stockCacheService = stockCacheService;
        this.nearbyCacheService = nearbyCacheService;
        this.stockUpdatePublisher = stockUpdatePublisher;
        this.outboxService = outboxService;
    }

    @Transactional
    public ListingResponse createListing(UUID ownerId, UUID storeId, CreateListingRequest request) {
        Store store = storeRepository.findActiveByIdWithOwner(storeId)
                .orElseThrow(() -> new ResourceNotFoundException("STORE_NOT_FOUND", "Active store not found: " + storeId));

        if (!store.getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("You do not own this store");
        }

        ClearanceListing listing = new ClearanceListing(
                UUID.randomUUID(),
                store,
                request.itemName().trim(),
                request.description() == null ? null : request.description().trim(),
                request.originalPriceCents(),
                request.clearancePriceCents(),
                request.totalQty(),
                request.totalQty(),
                request.pickupStart(),
                request.pickupEnd(),
                ListingStatus.ACTIVE,
                Instant.now()
        );

        ClearanceListing saved = listingRepository.save(listing);

        outboxService.recordEvent(
                "LISTING",
                saved.getId(),
                OutboxService.EVENT_DROP_CREATED,
                Map.of(
                        "listingId", saved.getId(),
                        "storeId", store.getId(),
                        "storeName", store.getName(),
                        "itemName", saved.getItemName(),
                        "clearancePriceCents", saved.getClearancePriceCents(),
                        "totalQty", saved.getTotalQty(),
                        "pickupEnd", saved.getPickupEnd()
                )
        );

        StockUpdateEvent stockEvent = StockUpdateEvent.from(saved, saved.getCreatedAt());
        stockUpdatePublisher.runAfterCommit(() -> {
            stockCacheService.seedStock(saved.getId(), saved.getTotalQty(), saved.getPickupEnd());
            nearbyCacheService.evictAll();
        });
        stockUpdatePublisher.publishAfterCommit(stockEvent);

        return toListingResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<ListingResponse> getStoreActiveListings(UUID storeId) {
        storeRepository.findActiveByIdWithOwner(storeId)
                .orElseThrow(() -> new ResourceNotFoundException("STORE_NOT_FOUND", "Active store not found: " + storeId));

        return listingRepository.findActiveByStoreId(storeId).stream()
                .map(this::toListingResponse)
                .toList();
    }

    @Transactional
    public ListingResponse cancelListing(UUID ownerId, UUID listingId) {
        ClearanceListing listing = listingRepository.findByIdWithStoreAndOwner(listingId)
                .orElseThrow(() -> new ResourceNotFoundException("LISTING_NOT_FOUND", "Listing not found: " + listingId));

        if (!listing.getStore().getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("You do not own this listing's store");
        }

        listing.setStatus(ListingStatus.CANCELLED);
        ClearanceListing saved = listingRepository.save(listing);

        StockUpdateEvent stockEvent = StockUpdateEvent.from(saved, Instant.now());
        stockUpdatePublisher.runAfterCommit(() -> {
            stockCacheService.evictStock(saved.getId());
            nearbyCacheService.evictAll();
        });
        stockUpdatePublisher.publishAfterCommit(stockEvent);

        return toListingResponse(saved);
    }

    @Transactional(readOnly = true)
    public Page<NearbyListingResponse> findNearby(double lat, double lng, double radiusKm, int page, int size) {
        validateNearbyParams(lat, lng, radiusKm, page, size);

        var cached = nearbyCacheService.get(lat, lng, radiusKm, page, size);
        if (cached.isPresent()) {
            return cached.get();
        }

        double latDelta = Math.toDegrees(radiusKm / EARTH_RADIUS_KM);
        double cosLat = Math.max(Math.cos(Math.toRadians(lat)), 1e-4);
        double lngDelta = Math.toDegrees(radiusKm / (EARTH_RADIUS_KM * cosLat));

        double minLat = Math.max(-90.0, lat - latDelta);
        double maxLat = Math.min(90.0, lat + latDelta);
        double minLng = Math.max(-180.0, lng - lngDelta);
        double maxLng = Math.min(180.0, lng + lngDelta);

        Page<NearbyListingProjection> projections = listingRepository.findNearbyListings(
                lat, lng, radiusKm, minLat, maxLat, minLng, maxLng, PageRequest.of(page, size)
        );

        Page<NearbyListingResponse> result = projections.map(proj -> new NearbyListingResponse(
                proj.getListingId(),
                proj.getStoreId(),
                proj.getStoreName(),
                roundDistanceKm(proj.getDistanceKm()),
                proj.getItemName(),
                proj.getAvailableQty(),
                proj.getOriginalPriceCents(),
                proj.getClearancePriceCents(),
                dynamicPricingService.computeEffectivePriceCents(
                        proj.getOriginalPriceCents(),
                        proj.getClearancePriceCents(),
                        proj.getPickupEnd()
                ),
                proj.getPickupEnd()
        ));

        nearbyCacheService.put(lat, lng, radiusKm, page, size, result);
        return result;
    }

    private ListingResponse toListingResponse(ClearanceListing listing) {
        int effectivePrice = dynamicPricingService.computeEffectivePriceCents(
                listing.getOriginalPriceCents(),
                listing.getClearancePriceCents(),
                listing.getPickupEnd()
        );
        return ListingResponse.from(listing, effectivePrice);
    }

    private static void validateNearbyParams(double lat, double lng, double radiusKm, int page, int size) {
        if (lat < -90.0 || lat > 90.0) {
            throw new BadRequestException("INVALID_COORDINATES", "Latitude must be between -90 and 90");
        }
        if (lng < -180.0 || lng > 180.0) {
            throw new BadRequestException("INVALID_COORDINATES", "Longitude must be between -180 and 180");
        }
        if (radiusKm <= 0.0 || radiusKm > 100.0) {
            throw new BadRequestException("INVALID_RADIUS", "radiusKm must be > 0 and <= 100");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("INVALID_PAGINATION", "page must be >= 0 and size between 1 and 100");
        }
    }

    private static double roundDistanceKm(double distanceKm) {
        return Math.round(distanceKm * 1000.0) / 1000.0;
    }
}
