package com.cricketauction.auction.internal;

import com.cricketauction.media.StoredBlob;
import io.swagger.v3.oas.annotations.Operation;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Auction image upload (owner) and download (public) endpoints (FEAT-025). */
@RestController
@RequestMapping("/api/v1/auctions/{id}/image")
class AuctionImageController {

    private final AuctionImageService images;

    AuctionImageController(AuctionImageService images) {
        this.images = images;
    }

    @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Upload or replace the auction image (owner only, any status; PNG/JPEG/WebP, max 5 MB)",
            description = "Errors: 401 UNAUTHENTICATED, 403 FORBIDDEN, 404 AUCTION_NOT_FOUND, 403 NOT_AUCTION_OWNER, "
                    + "413 IMAGE_TOO_LARGE, 415 IMAGE_INVALID_TYPE (checked in this order). The returned imageUrl "
                    + "changes on every replacement.")
    AuctionImageResponse upload(
            @PathVariable String id,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal Jwt jwt) {
        return images.upload(id, Long.parseLong(jwt.getSubject()), file);
    }

    @GetMapping
    @Operation(summary = "Download the auction image (public)",
            description = "404 AUCTION_NOT_FOUND, or 404 IMAGE_NOT_FOUND when the auction has no image.")
    ResponseEntity<byte[]> download(@PathVariable String id) {
        StoredBlob blob = images.download(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(blob.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(blob.bytes());
    }
}
