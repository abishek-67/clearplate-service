package com.clearplate.clearance.listing;

import com.clearplate.clearance.store.Store;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "clearance_listings")
public class ClearanceListing {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_id", nullable = false)
    private Store store;

    @Column(name = "item_name", nullable = false, length = 150)
    private String itemName;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "original_price_cents", nullable = false)
    private int originalPriceCents;

    @Column(name = "clearance_price_cents", nullable = false)
    private int clearancePriceCents;

    @Column(name = "total_qty", nullable = false)
    private int totalQty;

    @Column(name = "available_qty", nullable = false)
    private int availableQty;

    @Column(name = "pickup_start", nullable = false)
    private Instant pickupStart;

    @Column(name = "pickup_end", nullable = false)
    private Instant pickupEnd;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ListingStatus status;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ClearanceListing() {
    }

    public ClearanceListing(
            UUID id,
            Store store,
            String itemName,
            String description,
            int originalPriceCents,
            int clearancePriceCents,
            int totalQty,
            int availableQty,
            Instant pickupStart,
            Instant pickupEnd,
            ListingStatus status,
            Instant createdAt
    ) {
        this.id = id;
        this.store = store;
        this.itemName = itemName;
        this.description = description;
        this.originalPriceCents = originalPriceCents;
        this.clearancePriceCents = clearancePriceCents;
        this.totalQty = totalQty;
        this.availableQty = availableQty;
        this.pickupStart = pickupStart;
        this.pickupEnd = pickupEnd;
        this.status = status;
        this.createdAt = createdAt;
    }

    @PrePersist
    void prePersist() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public Store getStore() {
        return store;
    }

    public String getItemName() {
        return itemName;
    }

    public String getDescription() {
        return description;
    }

    public int getOriginalPriceCents() {
        return originalPriceCents;
    }

    public int getClearancePriceCents() {
        return clearancePriceCents;
    }

    public int getTotalQty() {
        return totalQty;
    }

    public int getAvailableQty() {
        return availableQty;
    }

    public Instant getPickupStart() {
        return pickupStart;
    }

    public Instant getPickupEnd() {
        return pickupEnd;
    }

    public ListingStatus getStatus() {
        return status;
    }

    public void setStatus(ListingStatus status) {
        this.status = status;
    }

    public void decrementStock(int quantity) {
        if (quantity <= 0 || availableQty < quantity) {
            throw new IllegalStateException("Insufficient stock to decrement");
        }
        this.availableQty -= quantity;
        if (this.availableQty == 0) {
            this.status = ListingStatus.SOLD_OUT;
        }
    }

    public void restoreStock(int quantity, Instant now) {
        if (quantity <= 0) {
            return;
        }
        this.availableQty = Math.min(this.totalQty, this.availableQty + quantity);
        if (this.status == ListingStatus.SOLD_OUT && this.availableQty > 0 && this.pickupEnd.isAfter(now)) {
            this.status = ListingStatus.ACTIVE;
        }
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
