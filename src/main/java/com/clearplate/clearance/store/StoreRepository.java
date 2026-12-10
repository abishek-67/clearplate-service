package com.clearplate.clearance.store;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StoreRepository extends JpaRepository<Store, UUID> {

    @Query("SELECT s FROM Store s JOIN FETCH s.owner WHERE s.owner.id = :ownerId ORDER BY s.createdAt DESC")
    List<Store> findAllByOwnerId(@Param("ownerId") UUID ownerId);

    @Query("SELECT s FROM Store s JOIN FETCH s.owner WHERE s.id = :storeId AND s.active = true")
    Optional<Store> findActiveByIdWithOwner(@Param("storeId") UUID storeId);
}
