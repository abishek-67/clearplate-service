package com.clearplate.clearance.store;

import com.clearplate.clearance.common.security.AuthenticatedUser;
import com.clearplate.clearance.store.dto.CreateStoreRequest;
import com.clearplate.clearance.store.dto.StoreResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/stores")
public class StoreController {

    private final StoreService storeService;

    public StoreController(StoreService storeService) {
        this.storeService = storeService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('STORE_OWNER')")
    public StoreResponse createStore(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @Valid @RequestBody CreateStoreRequest request
    ) {
        return storeService.createStore(principal.id(), request);
    }

    @GetMapping("/my")
    @PreAuthorize("hasRole('STORE_OWNER')")
    public List<StoreResponse> getMyStores(@AuthenticationPrincipal AuthenticatedUser principal) {
        return storeService.getStoresByOwner(principal.id());
    }

    @GetMapping("/{storeId}")
    public StoreResponse getStore(@PathVariable UUID storeId) {
        return storeService.getActiveStore(storeId);
    }
}
