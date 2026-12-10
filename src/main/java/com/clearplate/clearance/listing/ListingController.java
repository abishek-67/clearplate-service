package com.clearplate.clearance.listing;

import com.clearplate.clearance.common.security.AuthenticatedUser;
import com.clearplate.clearance.listing.dto.CreateListingRequest;
import com.clearplate.clearance.listing.dto.ListingResponse;
import com.clearplate.clearance.listing.dto.NearbyListingResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ListingController {

    private final ListingService listingService;

    public ListingController(ListingService listingService) {
        this.listingService = listingService;
    }

    @PostMapping("/stores/{storeId}/listings")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('STORE_OWNER')")
    public ListingResponse createListing(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable UUID storeId,
            @Valid @RequestBody CreateListingRequest request
    ) {
        return listingService.createListing(principal.id(), storeId, request);
    }

    @GetMapping("/stores/{storeId}/listings")
    public List<ListingResponse> getStoreListings(@PathVariable UUID storeId) {
        return listingService.getStoreActiveListings(storeId);
    }

    @PatchMapping("/listings/{listingId}/cancel")
    @PreAuthorize("hasRole('STORE_OWNER')")
    public ListingResponse cancelListing(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable UUID listingId
    ) {
        return listingService.cancelListing(principal.id(), listingId);
    }

    @GetMapping("/listings/nearby")
    public Page<NearbyListingResponse> getNearbyListings(
            @RequestParam double lat,
            @RequestParam double lng,
            @RequestParam(defaultValue = "3") double radiusKm,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return listingService.findNearby(lat, lng, radiusKm, page, size);
    }
}
