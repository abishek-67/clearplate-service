package com.clearplate.clearance.listing.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public record CreateListingRequest(
        @NotBlank(message = "Item name is required")
        @Size(max = 150, message = "Item name must not exceed 150 characters")
        String itemName,

        @Size(max = 2000, message = "Description must not exceed 2000 characters")
        String description,

        @NotNull(message = "Original price is required")
        @Positive(message = "Original price must be positive")
        Integer originalPriceCents,

        @NotNull(message = "Clearance price is required")
        @Positive(message = "Clearance price must be positive")
        Integer clearancePriceCents,

        @NotNull(message = "Total quantity is required")
        @Positive(message = "Total quantity must be greater than 0")
        Integer totalQty,

        @NotNull(message = "Pickup start time is required")
        Instant pickupStart,

        @NotNull(message = "Pickup end time is required")
        Instant pickupEnd
) {
    @AssertTrue(message = "Clearance price must not exceed original price")
    public boolean isClearancePriceValid() {
        if (clearancePriceCents == null || originalPriceCents == null) {
            return true;
        }
        return clearancePriceCents <= originalPriceCents;
    }

    @AssertTrue(message = "Pickup end must be after pickup start")
    public boolean isPickupWindowValid() {
        if (pickupStart == null || pickupEnd == null) {
            return true;
        }
        return pickupEnd.isAfter(pickupStart);
    }
}
