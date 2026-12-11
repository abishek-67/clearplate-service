package com.clearplate.clearance.listing;

import com.clearplate.clearance.listing.dto.NearbyListingResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class NearbyCacheService {

    private static final Logger log = LoggerFactory.getLogger(NearbyCacheService.class);
    private static final String VERSION_KEY = "listings:nearby:ver";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration ttl;

    public NearbyCacheService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${app.cache.nearby-ttl-seconds:15}") long nearbyTtlSeconds
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ttl = Duration.ofSeconds(Math.max(1L, nearbyTtlSeconds));
    }

    public Optional<Page<NearbyListingResponse>> get(double lat, double lng, double radiusKm, int page, int size) {
        String key = buildKey(currentVersion(), lat, lng, radiusKm, page, size);
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            CachedNearbyPage cached = objectMapper.readValue(json, CachedNearbyPage.class);
            return Optional.of(new PageImpl<>(
                    cached.content(),
                    PageRequest.of(cached.page(), cached.size()),
                    cached.totalElements()
            ));
        } catch (JsonProcessingException ex) {
            log.warn("Failed to deserialize cached nearby page for key {}", key, ex);
            return Optional.empty();
        }
    }

    public void put(
            double lat,
            double lng,
            double radiusKm,
            int page,
            int size,
            Page<NearbyListingResponse> pageData
    ) {
        String key = buildKey(currentVersion(), lat, lng, radiusKm, page, size);
        try {
            CachedNearbyPage payload = new CachedNearbyPage(
                    pageData.getContent(),
                    pageData.getNumber(),
                    pageData.getSize(),
                    pageData.getTotalElements()
            );
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(payload), ttl);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize nearby page for cache key {}", key, ex);
        }
    }

    public void evictAll() {
        redisTemplate.opsForValue().increment(VERSION_KEY);
    }

    private String currentVersion() {
        String version = redisTemplate.opsForValue().get(VERSION_KEY);
        return version == null ? "0" : version;
    }

    private static String buildKey(String version, double lat, double lng, double radiusKm, int page, int size) {
        return String.format(
                Locale.ROOT,
                "listings:nearby:v%s:%.3f:%.3f:%.1f:%d:%d",
                version,
                lat,
                lng,
                radiusKm,
                page,
                size
        );
    }

    public record CachedNearbyPage(
            List<NearbyListingResponse> content,
            int page,
            int size,
            long totalElements
    ) {
    }
}
