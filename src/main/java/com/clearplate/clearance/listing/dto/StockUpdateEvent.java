package com.clearplate.clearance.listing.dto;

import com.clearplate.clearance.listing.ClearanceListing;
import com.clearplate.clearance.listing.ListingStatus;
import java.time.Instant;
import java.util.UUID;

public record StockUpdateEvent(
        UUID storeId,
        UUID listingId,
        String itemName,
        int availableQty,
        ListingStatus status,
        Instant updatedAt
) {
    public static StockUpdateEvent from(ClearanceListing listing, Instant updatedAt) {
        return new StockUpdateEvent(
                listing.getStore().getId(),
                listing.getId(),
                listing.getItemName(),
                listing.getAvailableQty(),
                listing.getStatus(),
                updatedAt
        );
    }
}
