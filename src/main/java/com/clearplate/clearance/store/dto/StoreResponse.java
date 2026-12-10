package com.clearplate.clearance.store.dto;

import com.clearplate.clearance.store.Store;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

public record StoreResponse(
        UUID id,
        UUID ownerId,
        String name,
        String address,
        BigDecimal latitude,
        BigDecimal longitude,
        LocalTime closingTime,
        boolean active,
        Instant createdAt
) {
    public static StoreResponse from(Store store) {
        return new StoreResponse(
                store.getId(),
                store.getOwner().getId(),
                store.getName(),
                store.getAddress(),
                store.getLatitude(),
                store.getLongitude(),
                store.getClosingTime(),
                store.isActive(),
                store.getCreatedAt()
        );
    }
}
