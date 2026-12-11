package com.clearplate.clearance.common.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
        boolean enabled,
        long ordersLimit,
        long ordersWindowSeconds,
        long authLimit,
        long authWindowSeconds
) {
    public RateLimitProperties {
        if (ordersLimit <= 0) {
            ordersLimit = 60;
        }
        if (ordersWindowSeconds <= 0) {
            ordersWindowSeconds = 60;
        }
        if (authLimit <= 0) {
            authLimit = 300;
        }
        if (authWindowSeconds <= 0) {
            authWindowSeconds = 60;
        }
    }
}
