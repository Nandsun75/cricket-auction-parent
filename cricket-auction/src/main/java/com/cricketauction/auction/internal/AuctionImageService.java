package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.validation.ImageUpload;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobCleanups;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Auction image upload/replace and download (FEAT-025). The owner may change the image in any status because it
 * does not affect bidding (BR-3). Check order: 404 AUCTION_NOT_FOUND, 403 NOT_AUCTION_OWNER, 413 IMAGE_TOO_LARGE,
 * 415 IMAGE_INVALID_TYPE.
 */
@Service
class AuctionImageService {

    private final AuctionRepository repository;
    private final BlobStorage blobStorage;
    private final Clock clock;

    AuctionImageService(AuctionRepository repository, BlobStorage blobStorage, Clock clock) {
        this.repository = repository;
        this.blobStorage = blobStorage;
        this.clock = clock;
    }

    @Transactional
    AuctionImageResponse upload(String publicId, long actingUserId, MultipartFile file) {
        // FOR UPDATE serialises concurrent replacements so no old blob is orphaned
        AuctionRow row = repository.findByPublicIdForUpdate(publicId)
                .orElseThrow(AuctionImageService::auctionNotFound);
        if (row.ownerUserId() != actingUserId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_AUCTION_OWNER",
                    "Only the auction owner can perform this action.");
        }
        ImageUpload.ValidatedImage image = ImageUpload.validate(file,
                "IMAGE_TOO_LARGE", "The image must be at most 5 MB.",
                "IMAGE_INVALID_TYPE", "The image must be a PNG, JPEG or WebP file.",
                HttpStatus.UNSUPPORTED_MEDIA_TYPE, true);

        String newKey = "auctions/" + row.id() + "/image/" + UUID.randomUUID() + image.extension();
        blobStorage.put(newKey, image.contentType(), image.bytes());
        BlobCleanups.deleteAfterRollback(blobStorage, newKey);

        int updated = repository.updateImage(row.id(), newKey, image.contentType(),
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        if (updated == 0) {
            BlobCleanups.deleteQuietly(blobStorage, newKey);
            throw auctionNotFound();
        }
        if (row.imageKey() != null) {
            BlobCleanups.deleteAfterCommit(blobStorage, List.of(row.imageKey()));
        }
        FinalLog.event("blob", "auction.image.upload", "auctionId=" + publicId);
        return new AuctionImageResponse(repository.findById(row.id()).orElseThrow().imageUrl());
    }

    @Transactional(readOnly = true)
    StoredBlob download(String publicId) {
        AuctionRepository.ImageRef image = repository.findImage(publicId)
                .orElseThrow(AuctionImageService::auctionNotFound);
        if (image.key() == null) {
            throw imageNotFound();
        }
        return blobStorage.get(image.key()).orElseThrow(AuctionImageService::imageNotFound);
    }

    /** Removes the image blob once the auction row is deleted (runs inside the delete transaction). */
    @EventListener
    void onAuctionDeleting(AuctionDeleting event) {
        repository.findImageKey(event.auctionId())
                .ifPresent(key -> BlobCleanups.deleteAfterCommit(blobStorage, List.of(key)));
    }

    private static ApiException auctionNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found.");
    }

    private static ApiException imageNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "IMAGE_NOT_FOUND", "This auction has no image.");
    }
}
