package com.clearplate.clearance.listing;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ClearanceListingRepository extends JpaRepository<ClearanceListing, UUID> {

    @Query("""
            SELECT l FROM ClearanceListing l
            JOIN FETCH l.store s
            WHERE s.id = :storeId
              AND l.status = com.clearplate.clearance.listing.ListingStatus.ACTIVE
            ORDER BY l.pickupEnd ASC
            """)
    List<ClearanceListing> findActiveByStoreId(@Param("storeId") UUID storeId);

    @Query("""
            SELECT l FROM ClearanceListing l
            JOIN FETCH l.store s
            JOIN FETCH s.owner
            WHERE l.id = :listingId
            """)
    Optional<ClearanceListing> findByIdWithStoreAndOwner(@Param("listingId") UUID listingId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM ClearanceListing l WHERE l.id IN :ids ORDER BY l.id ASC")
    List<ClearanceListing> findAllByIdInForUpdate(@Param("ids") List<UUID> ids);

    @Query(
            value = """
                    SELECT
                        cl.id AS listingId,
                        s.id AS storeId,
                        s.name AS storeName,
                        (6371.0 * acos(LEAST(1.0, GREATEST(-1.0,
                            cos(radians(:lat)) * cos(radians(CAST(s.latitude AS double precision)))
                            * cos(radians(CAST(s.longitude AS double precision)) - radians(:lng))
                            + sin(radians(:lat)) * sin(radians(CAST(s.latitude AS double precision)))
                        )))) AS distanceKm,
                        cl.item_name AS itemName,
                        cl.available_qty AS availableQty,
                        cl.original_price_cents AS originalPriceCents,
                        cl.clearance_price_cents AS clearancePriceCents,
                        cl.pickup_end AS pickupEnd
                    FROM clearance_listings cl
                    JOIN stores s ON s.id = cl.store_id
                    WHERE cl.status = 'ACTIVE'
                      AND cl.available_qty > 0
                      AND cl.pickup_end > NOW()
                      AND s.is_active = TRUE
                      AND s.latitude BETWEEN :minLat AND :maxLat
                      AND s.longitude BETWEEN :minLng AND :maxLng
                      AND (6371.0 * acos(LEAST(1.0, GREATEST(-1.0,
                            cos(radians(:lat)) * cos(radians(CAST(s.latitude AS double precision)))
                            * cos(radians(CAST(s.longitude AS double precision)) - radians(:lng))
                            + sin(radians(:lat)) * sin(radians(CAST(s.latitude AS double precision)))
                        )))) <= :radiusKm
                    ORDER BY distanceKm ASC, cl.pickup_end ASC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM clearance_listings cl
                    JOIN stores s ON s.id = cl.store_id
                    WHERE cl.status = 'ACTIVE'
                      AND cl.available_qty > 0
                      AND cl.pickup_end > NOW()
                      AND s.is_active = TRUE
                      AND s.latitude BETWEEN :minLat AND :maxLat
                      AND s.longitude BETWEEN :minLng AND :maxLng
                      AND (6371.0 * acos(LEAST(1.0, GREATEST(-1.0,
                            cos(radians(:lat)) * cos(radians(CAST(s.latitude AS double precision)))
                            * cos(radians(CAST(s.longitude AS double precision)) - radians(:lng))
                            + sin(radians(:lat)) * sin(radians(CAST(s.latitude AS double precision)))
                        )))) <= :radiusKm
                    """,
            nativeQuery = true
    )
    Page<NearbyListingProjection> findNearbyListings(
            @Param("lat") double lat,
            @Param("lng") double lng,
            @Param("radiusKm") double radiusKm,
            @Param("minLat") double minLat,
            @Param("maxLat") double maxLat,
            @Param("minLng") double minLng,
            @Param("maxLng") double maxLng,
            Pageable pageable
    );
}
