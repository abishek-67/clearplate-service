package com.clearplate.clearance.listing;

import com.clearplate.clearance.listing.dto.StockUpdateEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class StockUpdatePublisher {

    public static final String CHANNEL = "clearplate:stock-updates";
    private static final Logger log = LoggerFactory.getLogger(StockUpdatePublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public StockUpdatePublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public void publishAfterCommit(StockUpdateEvent event) {
        publishAllAfterCommit(List.of(event));
    }

    public void publishAllAfterCommit(List<StockUpdateEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        runAfterCommit(() -> events.forEach(this::publishNow));
    }

    public void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private void publishNow(StockUpdateEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.convertAndSend(CHANNEL, json);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize StockUpdateEvent for listing {}", event.listingId(), ex);
        } catch (Exception ex) {
            log.warn("Failed to publish StockUpdateEvent to Redis for listing {}", event.listingId(), ex);
        }
    }
}
