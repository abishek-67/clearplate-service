package com.clearplate.clearance.order;

import com.clearplate.clearance.common.security.AuthenticatedUser;
import com.clearplate.clearance.order.dto.CreateOrderRequest;
import com.clearplate.clearance.order.dto.OrderResponse;
import com.clearplate.clearance.order.dto.RedeemOrderRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<OrderResponse> createOrder(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        OrderService.CreateOrderResult result = orderService.createOrder(principal.id(), idempotencyKey, request);
        return ResponseEntity.status(result.statusCode()).body(result.response());
    }

    @PostMapping("/{orderId}/confirm")
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponse confirmOrder(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable UUID orderId
    ) {
        return orderService.confirmOrder(principal.id(), orderId);
    }

    @PostMapping("/{orderId}/redeem")
    @PreAuthorize("hasRole('STORE_OWNER')")
    public OrderResponse redeemOrder(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable UUID orderId,
            @Valid @RequestBody RedeemOrderRequest request
    ) {
        return orderService.redeemOrder(principal.id(), orderId, request);
    }

    @DeleteMapping("/{orderId}")
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponse cancelOrder(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable UUID orderId
    ) {
        return orderService.cancelOrder(principal.id(), orderId);
    }

    @GetMapping("/my")
    @PreAuthorize("hasRole('CUSTOMER')")
    public Page<OrderResponse> getMyOrders(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return orderService.getMyOrders(principal.id(), page, size);
    }
}
