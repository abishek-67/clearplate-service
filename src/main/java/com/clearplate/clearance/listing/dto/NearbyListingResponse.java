package com.clearplate.clearance.listing.dto;

import java.time.Instant;
import java.util.UUID;

public record NearbyListingResponse(
        UUID listingId,
        UUID storeId,
        String storeName,
        double distanceKm,
        String itemName,
        int availableQty,
        int originalPriceCents,
        int clearancePriceCents,
        int effectivePriceCents,
        Instant pickupEnd
) {
}
