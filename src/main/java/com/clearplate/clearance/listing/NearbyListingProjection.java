package com.clearplate.clearance.listing;

import java.time.Instant;
import java.util.UUID;

public interface NearbyListingProjection {

    UUID getListingId();

    UUID getStoreId();

    String getStoreName();

    Double getDistanceKm();

    String getItemName();

    Integer getAvailableQty();

    Integer getOriginalPriceCents();

    Integer getClearancePriceCents();

    Instant getPickupEnd();
}
