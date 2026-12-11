package com.clearplate.clearance.order;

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

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :orderId")
    Optional<Order> findByIdForUpdate(@Param("orderId") UUID orderId);

    @Query(
            value = """
                    SELECT * FROM orders
                    WHERE status = 'RESERVED'
                      AND expires_at <= NOW()
                    ORDER BY expires_at ASC
                    LIMIT :batchSize
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true
    )
    List<Order> findExpiredReservedOrdersForUpdate(@Param("batchSize") int batchSize);

    @Query("SELECT o.id FROM Order o WHERE o.user.id = :userId ORDER BY o.createdAt DESC")
    Page<UUID> findOrderIdsByUserId(@Param("userId") UUID userId, Pageable pageable);

    @Query("""
            SELECT DISTINCT o FROM Order o
            JOIN FETCH o.store
            JOIN FETCH o.items i
            JOIN FETCH i.listing
            WHERE o.id IN :ids
            ORDER BY o.createdAt DESC
            """)
    List<Order> findAllWithItemsByIdIn(@Param("ids") List<UUID> ids);
}
