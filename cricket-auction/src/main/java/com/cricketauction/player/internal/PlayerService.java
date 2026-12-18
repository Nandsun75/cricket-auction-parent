package com.cricketauction.player.internal;

import com.cricketauction.auction.AuctionCompleting;
import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobCleanups;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import com.cricketauction.player.PlayerMadeAvailable;
import com.cricketauction.player.PlayerStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Player CRUD, photo upload/download and auction deletion cleanup (FEAT-004). Every add and edit also links the
 * row to the registered user with its phone, or unlinks it (FEAT-021 BR-1, BR-2).
 */
@Service
class PlayerService {

    private final PlayerRepository repository;
    private final AuctionGuard auctionGuard;
    private final AuctionDirectory auctionDirectory;
    private final BlobStorage blobStorage;
    private final PlayerUserLinker userLinker;
    private final PlayerProperties properties;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    PlayerService(
            PlayerRepository repository,
            AuctionGuard auctionGuard,
            AuctionDirectory auctionDirectory,
            BlobStorage blobStorage,
            PlayerUserLinker userLinker,
            PlayerProperties properties,
            ApplicationEventPublisher events,
            Clock clock) {
        this.repository = repository;
        this.auctionGuard = auctionGuard;
        this.auctionDirectory = auctionDirectory;
        this.blobStorage = blobStorage;
        this.userLinker = userLinker;
        this.properties = properties;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    PlayerResponse create(String auctionPublicId, long actingUserId, PlayerValidator.ValidPlayer valid) {
        AuctionRef auction = auctionGuard.lockForAdd(auctionPublicId, actingUserId, ChangeScope.PLAYERS);

        int maxPlayers = properties.maxPlayers();
        int currentCount = repository.countByAuction(auction.id());
        if (currentCount >= maxPlayers) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_LIMIT_REACHED",
                    "Auction has reached the maximum of " + maxPlayers + " players.")
                    .withProperty("currentPlayers", currentCount)
                    .withProperty("maxPlayers", maxPlayers);
        }

        PlayerValidator.validateBasePriceRange(valid.basePrice(), auction.minBid(), auction.budgetPerTeam());

        Instant now = nowMicros();
        long id;
        try {
            id = repository.insert(auction.id(), valid, userLinker.userIdFor(valid.phone()), now);
        } catch (DuplicateKeyException e) {
            throw duplicatePhone();
        }

        PlayerRow saved = repository.findByAuctionAndId(auction.id(), id).orElseThrow();
        FinalLog.event("domain", "player.created", "playerId=" + id);
        return saved.toResponse(auction.publicId(), true);
    }

    @Transactional(readOnly = true)
    List<PlayerResponse> list(String auctionPublicId, Long actingUserId, PlayerValidator.ListQuery query) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        boolean isOwner = actingUserId != null && auction.ownerUserId() == actingUserId;
        return repository.findAll(auction.id(), query.statuses(), query.soldTeamId()).stream()
                .map(row -> row.toResponse(auction.publicId(), isOwner))
                .toList();
    }

    @Transactional(readOnly = true)
    PlayerResponse get(String auctionPublicId, String rawPlayerId, Long actingUserId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        long playerId = requirePlayerId(rawPlayerId);
        PlayerRow row = repository.findByAuctionAndId(auction.id(), playerId)
                .orElseThrow(PlayerService::playerNotFound);
        boolean isOwner = actingUserId != null && auction.ownerUserId() == actingUserId;
        return row.toResponse(auction.publicId(), isOwner);
    }

    @Transactional
    PlayerResponse update(String auctionPublicId, String rawPlayerId, long actingUserId,
                          PlayerValidator.ValidUpdate update) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.PLAYERS);
        PlayerValidator.validateBasePriceRange(
                update.player().basePrice(), auction.minBid(), auction.budgetPerTeam());

        long playerId = requirePlayerId(rawPlayerId);
        Instant now = nowMicros();
        int updated;
        try {
            updated = repository.updateAvailable(auction.id(), playerId, update.version(), update.player(),
                    userLinker.userIdFor(update.player().phone()), now);
        } catch (DuplicateKeyException e) {
            throw duplicatePhone();
        }

        if (updated == 0) {
            PlayerRow current = repository.findByAuctionAndId(auction.id(), playerId)
                    .orElseThrow(PlayerService::playerNotFound);
            checkMutable(current);
            throw new OptimisticLockingFailureException("player " + playerId + " version " + update.version());
        }

        PlayerRow saved = repository.findByAuctionAndId(auction.id(), playerId).orElseThrow();
        FinalLog.event("domain", "player.updated", "playerId=" + playerId + " version=" + saved.version());
        return saved.toResponse(auction.publicId(), true);
    }

    @Transactional
    void delete(String auctionPublicId, String rawPlayerId, long actingUserId) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.PLAYERS);
        long playerId = requirePlayerId(rawPlayerId);

        PlayerRepository.DeleteResult result = repository.deleteAvailable(auction.id(), playerId);
        if (!result.deleted()) {
            PlayerRow current = repository.findByAuctionAndId(auction.id(), playerId)
                    .orElseThrow(PlayerService::playerNotFound);
            if (current.retained()) {
                // FEAT-027 BR-9: release the retained player first.
                throw new ApiException(HttpStatus.CONFLICT, "PLAYER_RETAINED",
                        "Player is retained by a team; release the player before removing it.")
                        .withProperty("soldTeamId", current.soldTeamId());
            }
            checkMutable(current);
            throw playerNotFound();
        }

        if (result.photoKey() != null) {
            BlobCleanups.deleteAfterCommit(blobStorage, List.of(result.photoKey()));
        }
        FinalLog.event("domain", "player.deleted", "playerId=" + playerId);
    }

    @Transactional
    PlayerResponse uploadPhoto(String auctionPublicId, String rawPlayerId, long actingUserId,
                               PlayerValidator.ValidatedPhoto photo) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.PLAYERS);
        long playerId = requirePlayerId(rawPlayerId);

        PlayerRow existing = repository.findByAuctionAndId(auction.id(), playerId)
                .orElseThrow(PlayerService::playerNotFound);
        checkMutable(existing);

        String newKey = "players/" + auction.id() + "/" + playerId + "/" + UUID.randomUUID() + photo.extension();
        blobStorage.put(newKey, photo.contentType(), photo.bytes());
        BlobCleanups.deleteAfterRollback(blobStorage, newKey);

        int updated = repository.updatePhotoAvailable(
                auction.id(), playerId, newKey, photo.contentType(), nowMicros());
        if (updated == 0) {
            BlobCleanups.deleteQuietly(blobStorage, newKey);
            PlayerRow current = repository.findByAuctionAndId(auction.id(), playerId)
                    .orElseThrow(PlayerService::playerNotFound);
            checkMutable(current);
            throw playerNotFound();
        }

        if (existing.photoKey() != null) {
            BlobCleanups.deleteAfterCommit(blobStorage, List.of(existing.photoKey()));
        }
        FinalLog.event("blob", "photo.upload");
        PlayerRow saved = repository.findByAuctionAndId(auction.id(), playerId).orElseThrow();
        return saved.toResponse(auction.publicId(), true);
    }

    /**
     * Returns an {@code UNSOLD} player to {@code AVAILABLE} while the auction is {@code LIVE}
     * (FEAT-019 BR-1..BR-5).
     */
    @Transactional
    PlayerResponse makeAvailable(String auctionPublicId, String rawPlayerId, long actingUserId) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.LOTS);
        long playerId = requirePlayerId(rawPlayerId);

        int updated = repository.makeAvailable(auction.id(), playerId, nowMicros());
        if (updated == 0) {
            PlayerRow current = repository.findByAuctionAndId(auction.id(), playerId)
                    .orElseThrow(PlayerService::playerNotFound);
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_NOT_UNSOLD",
                    "Only an UNSOLD player can be made available (current status: " + current.status() + ").")
                    .withProperty("playerStatus", current.status().name());
        }

        PlayerRow saved = repository.findByAuctionAndId(auction.id(), playerId).orElseThrow();
        events.publishEvent(new PlayerMadeAvailable(auction.id(), playerId));
        FinalLog.event("domain", "player.made-available", "playerId=" + playerId + " version=" + saved.version());
        return saved.toResponse(auction.publicId(), true);
    }

    @Transactional(readOnly = true)
    StoredBlob getPhoto(String auctionPublicId, String rawPlayerId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        long playerId = requirePlayerId(rawPlayerId);
        PlayerRow row = repository.findByAuctionAndId(auction.id(), playerId)
                .orElseThrow(PlayerService::playerNotFound);
        if (row.photoKey() == null) {
            throw photoNotFound();
        }
        return blobStorage.get(row.photoKey()).orElseThrow(PlayerService::photoNotFound);
    }

    @EventListener
    void onAuctionCompleting(AuctionCompleting event) {
        repository.markAvailableUnsold(event.auctionId(), event.completedAt());
    }

    @EventListener
    void onAuctionDeleting(AuctionDeleting event) {
        List<String> photoKeys = repository.deleteAllByAuction(event.auctionId());
        BlobCleanups.deleteAfterCommit(blobStorage, photoKeys);
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static long requirePlayerId(String rawPlayerId) {
        Long id = PlayerValidator.parsePositiveId(rawPlayerId);
        if (id == null) {
            throw playerNotFound();
        }
        return id;
    }

    private static void checkMutable(PlayerRow row) {
        if (row.status() == PlayerStatus.IN_BIDDING) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_IN_BIDDING",
                    "Player is currently in bidding and cannot be modified.");
        }
        if (row.status() != PlayerStatus.AVAILABLE) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_LOCKED",
                    "Player cannot be modified in status " + row.status() + ".")
                    .withProperty("playerStatus", row.status().name());
        }
    }

    private static ApiException playerNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found.");
    }

    private static ApiException photoNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PHOTO_NOT_FOUND", "Player photo not found.");
    }

    private static ApiException duplicatePhone() {
        return new ApiException(HttpStatus.CONFLICT, "PLAYER_ALREADY_IN_AUCTION",
                "A player with this phone number is already in the auction.");
    }
}
