package com.clearplate.clearance.listing;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
public class StockCacheService {

    private static final String KEY_PREFIX = "listing:stock:";

    public enum ReserveOutcome {
        RESERVED,
        INSUFFICIENT_STOCK,
        CACHE_MISS
    }

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> reserveStockScript;
    private final DefaultRedisScript<Long> releaseStockScript;

    public StockCacheService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;

        this.reserveStockScript = new DefaultRedisScript<>();
        this.reserveStockScript.setLocation(new ClassPathResource("scripts/reserve_stock.lua"));
        this.reserveStockScript.setResultType(Long.class);

        this.releaseStockScript = new DefaultRedisScript<>();
        this.releaseStockScript.setLocation(new ClassPathResource("scripts/release_stock.lua"));
        this.releaseStockScript.setResultType(Long.class);
    }

    public void seedStock(UUID listingId, int availableQty, Instant pickupEnd) {
        Duration ttl = Duration.between(Instant.now(), pickupEnd);
        if (ttl.isNegative() || ttl.isZero()) {
            return;
        }
        redisTemplate.opsForValue().set(stockKey(listingId), String.valueOf(availableQty), ttl);
    }

    public void evictStock(UUID listingId) {
        redisTemplate.delete(stockKey(listingId));
    }

    public ReserveOutcome tryReserve(Map<UUID, Integer> quantitiesByListingId) {
        if (quantitiesByListingId.isEmpty()) {
            return ReserveOutcome.RESERVED;
        }

        List<String> keys = new ArrayList<>(quantitiesByListingId.size());
        Object[] args = new Object[quantitiesByListingId.size()];
        int idx = 0;
        for (Map.Entry<UUID, Integer> entry : quantitiesByListingId.entrySet()) {
            keys.add(stockKey(entry.getKey()));
            args[idx++] = String.valueOf(entry.getValue());
        }

        Long result = redisTemplate.execute(reserveStockScript, keys, args);
        if (result == null || result == -1L) {
            return ReserveOutcome.CACHE_MISS;
        }
        if (result == 0L) {
            return ReserveOutcome.INSUFFICIENT_STOCK;
        }
        return ReserveOutcome.RESERVED;
    }

    public void releaseStock(Map<UUID, Integer> quantitiesByListingId) {
        if (quantitiesByListingId.isEmpty()) {
            return;
        }

        List<String> keys = new ArrayList<>(quantitiesByListingId.size());
        Object[] args = new Object[quantitiesByListingId.size()];
        int idx = 0;
        for (Map.Entry<UUID, Integer> entry : quantitiesByListingId.entrySet()) {
            keys.add(stockKey(entry.getKey()));
            args[idx++] = String.valueOf(entry.getValue());
        }

        redisTemplate.execute(releaseStockScript, keys, args);
    }

    static String stockKey(UUID listingId) {
        return KEY_PREFIX + listingId;
    }
}
