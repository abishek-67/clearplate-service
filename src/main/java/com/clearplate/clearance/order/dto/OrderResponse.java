package com.clearplate.clearance.order.dto;

import com.clearplate.clearance.order.Order;
import com.clearplate.clearance.order.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        UUID userId,
        UUID storeId,
        OrderStatus status,
        int totalCents,
        String pickupOtp,
        Instant expiresAt,
        Instant createdAt,
        Instant updatedAt,
        List<OrderItemResponse> items
) {
    public static OrderResponse from(Order order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(OrderItemResponse::from)
                .toList();
        return new OrderResponse(
                order.getId(),
                order.getUser().getId(),
                order.getStore().getId(),
                order.getStatus(),
                order.getTotalCents(),
                order.getPickupOtp(),
                order.getExpiresAt(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                itemResponses
        );
    }
}
