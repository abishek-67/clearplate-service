package com.clearplate.clearance.listing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class DynamicPricingService {

    private static final Duration LAST_HOUR_THRESHOLD = Duration.ofMinutes(30);
    private static final double LAST_MINUTE_DISCOUNT_MULTIPLIER = 0.85;
    private static final double MIN_ORIGINAL_PRICE_FLOOR_RATIO = 0.20;

    private final Clock clock;

    @Autowired
    public DynamicPricingService() {
        this(Clock.systemUTC());
    }

    public DynamicPricingService(Clock clock) {
        this.clock = clock;
    }

    public int computeEffectivePriceCents(int originalPriceCents, int clearancePriceCents, Instant pickupEnd) {
        return computeEffectivePriceCents(originalPriceCents, clearancePriceCents, pickupEnd, Instant.now(clock));
    }

    public int computeEffectivePriceCents(
            int originalPriceCents,
            int clearancePriceCents,
            Instant pickupEnd,
            Instant now
    ) {
        Duration remaining = Duration.between(now, pickupEnd);
        if (remaining.compareTo(LAST_HOUR_THRESHOLD) <= 0) {
            int discounted = (int) Math.round(clearancePriceCents * LAST_MINUTE_DISCOUNT_MULTIPLIER);
            int floor = (int) Math.round(originalPriceCents * MIN_ORIGINAL_PRICE_FLOOR_RATIO);
            return Math.min(clearancePriceCents, Math.max(discounted, floor));
        }
        return clearancePriceCents;
    }
}
