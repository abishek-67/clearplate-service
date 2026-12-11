package com.clearplate.clearance.order.dto;

import com.clearplate.clearance.order.OrderItem;
import java.util.UUID;

public record OrderItemResponse(
        UUID id,
        UUID listingId,
        String itemName,
        int quantity,
        int lockedUnitPriceCents
) {
    public static OrderItemResponse from(OrderItem item) {
        return new OrderItemResponse(
                item.getId(),
                item.getListing().getId(),
                item.getListing().getItemName(),
                item.getQuantity(),
                item.getLockedUnitPriceCents()
        );
    }
}
