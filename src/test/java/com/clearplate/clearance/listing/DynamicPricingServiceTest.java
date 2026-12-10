package com.clearplate.clearance.listing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

class DynamicPricingServiceTest {

    private final DynamicPricingService pricingService = new DynamicPricingService();

    @Test
    void standardWindow_moreThan30MinutesRemaining_returnsClearancePrice() {
        Instant now = Instant.parse("2026-12-10T18:00:00Z");
        Instant pickupEnd = now.plus(45, ChronoUnit.MINUTES);

        int effective = pricingService.computeEffectivePriceCents(1000, 600, pickupEnd, now);

        assertThat(effective).isEqualTo(600);
    }

    @Test
    void last30Minutes_exactBoundaryAndInsideWindow_applies15PercentExtraDiscount() {
        Instant now = Instant.parse("2026-12-10T18:30:00Z");
        Instant exactly30Min = now.plus(30, ChronoUnit.MINUTES);
        Instant fifteenMin = now.plus(15, ChronoUnit.MINUTES);

        assertThat(pricingService.computeEffectivePriceCents(1000, 600, exactly30Min, now))
                .isEqualTo(510);
        assertThat(pricingService.computeEffectivePriceCents(1000, 500, fifteenMin, now))
                .isEqualTo(425);
    }

    @Test
    void last30Minutes_respects20PercentOriginalPriceFloor() {
        Instant now = Instant.parse("2026-12-10T18:45:00Z");
        Instant pickupEnd = now.plus(15, ChronoUnit.MINUTES);

        // 220 * 0.85 = 187, but 20% of 1000 = 200 floor
        int effective = pricingService.computeEffectivePriceCents(1000, 220, pickupEnd, now);

        assertThat(effective).isEqualTo(200);
    }

    @Test
    void last30Minutes_whenClearanceAlreadyBelowFloor_neverIncreasesPrice() {
        Instant now = Instant.parse("2026-12-10T18:50:00Z");
        Instant pickupEnd = now.plus(10, ChronoUnit.MINUTES);

        int effective = pricingService.computeEffectivePriceCents(1000, 150, pickupEnd, now);

        assertThat(effective).isEqualTo(150);
    }
}
