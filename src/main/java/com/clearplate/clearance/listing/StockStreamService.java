package com.clearplate.clearance.listing;

import com.clearplate.clearance.common.exception.ResourceNotFoundException;
import com.clearplate.clearance.listing.dto.StockUpdateEvent;
import com.clearplate.clearance.store.StoreRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class StockStreamService implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(StockStreamService.class);
    private static final long SSE_TIMEOUT_MS = 30 * 60 * 1000L;

    private final StoreRepository storeRepository;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByStore = new ConcurrentHashMap<>();

    public StockStreamService(StoreRepository storeRepository, ObjectMapper objectMapper) {
        this.storeRepository = storeRepository;
        this.objectMapper = objectMapper;
    }

    public SseEmitter subscribe(UUID storeId) {
        storeRepository.findActiveByIdWithOwner(storeId)
                .orElseThrow(() -> new ResourceNotFoundException("STORE_NOT_FOUND", "Active store not found: " + storeId));

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        emittersByStore.computeIfAbsent(storeId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);

        Runnable cleanup = () -> removeEmitter(storeId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        try {
            emitter.send(SseEmitter.event().name("connected").data("subscribed"));
        } catch (IOException ex) {
            cleanup.run();
            emitter.completeWithError(ex);
        }

        return emitter;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        try {
            StockUpdateEvent event = objectMapper.readValue(body, StockUpdateEvent.class);
            broadcast(event);
        } catch (Exception ex) {
            log.warn("Failed to process Redis stock update message: {}", body, ex);
        }
    }

    private void broadcast(StockUpdateEvent event) {
        List<SseEmitter> emitters = emittersByStore.get(event.storeId());
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name("stock-update")
                        .id(event.listingId().toString())
                        .data(event, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException ex) {
                removeEmitter(event.storeId(), emitter);
            }
        }
    }

    private void removeEmitter(UUID storeId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByStore.get(storeId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                emittersByStore.remove(storeId, list);
            }
        }
    }

    @PreDestroy
    void completeAllEmitters() {
        emittersByStore.values().forEach(list -> list.forEach(SseEmitter::complete));
        emittersByStore.clear();
    }
}
