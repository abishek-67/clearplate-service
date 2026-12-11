package com.clearplate.clearance.listing;

import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/stores")
public class StockStreamController {

    private final StockStreamService stockStreamService;

    public StockStreamController(StockStreamService stockStreamService) {
        this.stockStreamService = stockStreamService;
    }

    @GetMapping(path = "/{storeId}/listings/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamStoreStock(@PathVariable UUID storeId) {
        return stockStreamService.subscribe(storeId);
    }
}
