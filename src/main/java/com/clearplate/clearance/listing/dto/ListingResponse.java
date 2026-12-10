package com.clearplate.clearance.listing.dto;

import com.clearplate.clearance.listing.ClearanceListing;
import com.clearplate.clearance.listing.ListingStatus;
import java.time.Instant;
import java.util.UUID;

public record ListingResponse(
        UUID id,
        UUID storeId,
        String itemName,
        String description,
        int originalPriceCents,
        int clearancePriceCents,
        int effectivePriceCents,
        int totalQty,
        int availableQty,
        Instant pickupStart,
        Instant pickupEnd,
        ListingStatus status,
        Instant createdAt
) {
    public static ListingResponse from(ClearanceListing listing, int effectivePriceCents) {
        return new ListingResponse(
                listing.getId(),
                listing.getStore().getId(),
                listing.getItemName(),
                listing.getDescription(),
                listing.getOriginalPriceCents(),
                listing.getClearancePriceCents(),
                effectivePriceCents,
                listing.getTotalQty(),
                listing.getAvailableQty(),
                listing.getPickupStart(),
                listing.getPickupEnd(),
                listing.getStatus(),
                listing.getCreatedAt()
        );
    }
}
