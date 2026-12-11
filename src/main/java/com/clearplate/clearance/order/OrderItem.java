package com.clearplate.clearance.order;

import com.clearplate.clearance.listing.ClearanceListing;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "order_items")
public class OrderItem {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "listing_id", nullable = false)
    private ClearanceListing listing;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "locked_unit_price_cents", nullable = false)
    private int lockedUnitPriceCents;

    protected OrderItem() {
    }

    public OrderItem(UUID id, ClearanceListing listing, int quantity, int lockedUnitPriceCents) {
        this.id = id;
        this.listing = listing;
        this.quantity = quantity;
        this.lockedUnitPriceCents = lockedUnitPriceCents;
    }

    @PrePersist
    void prePersist() {
        if (id == null) {
            id = UUID.randomUUID();
        }
    }

    void assignOrder(Order order) {
        this.order = order;
    }

    public UUID getId() {
        return id;
    }

    public Order getOrder() {
        return order;
    }

    public ClearanceListing getListing() {
        return listing;
    }

    public int getQuantity() {
        return quantity;
    }

    public int getLockedUnitPriceCents() {
        return lockedUnitPriceCents;
    }
}
