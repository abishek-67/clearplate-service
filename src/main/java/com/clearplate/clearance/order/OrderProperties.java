package com.clearplate.clearance.order;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.order")
public record OrderProperties(
        long holdTtlMinutes,
        long expirySweepMs,
        int expiryBatchSize
) {
    public OrderProperties {
        if (holdTtlMinutes <= 0) {
            holdTtlMinutes = 5;
        }
        if (expirySweepMs <= 0) {
            expirySweepMs = 30_000;
        }
        if (expiryBatchSize <= 0) {
            expiryBatchSize = 50;
        }
    }
}
