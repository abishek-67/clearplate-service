package com.clearplate.clearance.listing;

import com.clearplate.clearance.common.exception.BadRequestException;
import com.clearplate.clearance.common.exception.ResourceNotFoundException;
import com.clearplate.clearance.listing.dto.CreateListingRequest;
import com.clearplate.clearance.listing.dto.ListingResponse;
import com.clearplate.clearance.listing.dto.NearbyListingResponse;
import com.clearplate.clearance.store.Store;
import com.clearplate.clearance.store.StoreRepository;
import java.time.Instant;
import java.util.List;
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

    public ListingService(
            ClearanceListingRepository listingRepository,
            StoreRepository storeRepository,
            DynamicPricingService dynamicPricingService
    ) {
        this.listingRepository = listingRepository;
        this.storeRepository = storeRepository;
        this.dynamicPricingService = dynamicPricingService;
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
        return toListingResponse(saved);
    }

    @Transactional(readOnly = true)
    public Page<NearbyListingResponse> findNearby(double lat, double lng, double radiusKm, int page, int size) {
        validateNearbyParams(lat, lng, radiusKm, page, size);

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

        return projections.map(proj -> new NearbyListingResponse(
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
