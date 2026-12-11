package com.clearplate.clearance.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OrderExpirySweeper {

    private static final Logger log = LoggerFactory.getLogger(OrderExpirySweeper.class);

    private final OrderService orderService;

    public OrderExpirySweeper(OrderService orderService) {
        this.orderService = orderService;
    }

    @Scheduled(fixedDelayString = "${app.order.expiry-sweep-ms:30000}")
    public void scheduledSweep() {
        int expired = expireStaleOrders();
        if (expired > 0) {
            log.info("Expired {} stale RESERVED orders and restored stock", expired);
        }
    }

    public int expireStaleOrders() {
        return orderService.expireStaleOrders();
    }
}
