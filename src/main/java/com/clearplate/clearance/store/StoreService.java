package com.clearplate.clearance.store;

import com.clearplate.clearance.auth.User;
import com.clearplate.clearance.auth.UserRepository;
import com.clearplate.clearance.common.exception.ResourceNotFoundException;
import com.clearplate.clearance.common.exception.UnauthorizedException;
import com.clearplate.clearance.store.dto.CreateStoreRequest;
import com.clearplate.clearance.store.dto.StoreResponse;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StoreService {

    private final StoreRepository storeRepository;
    private final UserRepository userRepository;

    public StoreService(StoreRepository storeRepository, UserRepository userRepository) {
        this.storeRepository = storeRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public StoreResponse createStore(UUID ownerId, CreateStoreRequest request) {
        User owner = userRepository.findById(ownerId)
                .orElseThrow(() -> new UnauthorizedException("USER_NOT_FOUND", "Authenticated owner not found"));

        Store store = new Store(
                UUID.randomUUID(),
                owner,
                request.name().trim(),
                request.address().trim(),
                request.latitude().setScale(6, RoundingMode.HALF_UP),
                request.longitude().setScale(6, RoundingMode.HALF_UP),
                request.closingTime(),
                true,
                Instant.now()
        );

        Store saved = storeRepository.save(store);
        return StoreResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<StoreResponse> getStoresByOwner(UUID ownerId) {
        return storeRepository.findAllByOwnerId(ownerId).stream()
                .map(StoreResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public StoreResponse getActiveStore(UUID storeId) {
        Store store = storeRepository.findActiveByIdWithOwner(storeId)
                .orElseThrow(() -> new ResourceNotFoundException("STORE_NOT_FOUND", "Active store not found: " + storeId));
        return StoreResponse.from(store);
    }
}
