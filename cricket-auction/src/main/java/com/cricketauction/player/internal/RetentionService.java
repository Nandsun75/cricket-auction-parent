package com.cricketauction.player.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurses;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.OptionalInt;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Retain, change and release players before the auction starts (FEAT-027, ADR-0027). A retained player is a SOLD
 * player with {@code retained = true}; its price goes through the team purse ({@link TeamPurses}) in the same
 * transaction, so squads, purse and the live {@code maxBid} stay right.
 * <p>
 * Check order: guard (404 {@code AUCTION_NOT_FOUND} → 403 {@code NOT_AUCTION_OWNER} → 409 {@code AUCTION_LOCKED}
 * unless DRAFT) → 409 {@code RETENTION_NOT_ENABLED} (retain) → 404 {@code TEAM_NOT_FOUND} → 404
 * {@code PLAYER_NOT_FOUND} → 400 {@code VALIDATION_FAILED} (price below {@code minBid}) → 409
 * {@code PLAYER_NOT_AVAILABLE} → 409 {@code RETENTION_LIMIT_REACHED} → 409 {@code CAPTAINCY_TAKEN} (FEAT-028) →
 * 409 {@code PURSE_CHECK_FAILED}. Change replaces the player's captaincy ({@code null} clears it).
 * Retain and change lock the auction row {@code FOR UPDATE}, so retentions of one auction run one at a time
 * and the per-team limit cannot be passed by concurrent requests.
 */
@Service
class RetentionService {

    private final PlayerRepository repository;
    private final AuctionGuard auctionGuard;
    private final AuctionDirectory auctionDirectory;
    private final TeamDirectory teamDirectory;
    private final TeamPurses teamPurses;
    private final Clock clock;

    RetentionService(
            PlayerRepository repository,
            AuctionGuard auctionGuard,
            AuctionDirectory auctionDirectory,
            TeamDirectory teamDirectory,
            TeamPurses teamPurses,
            Clock clock) {
        this.repository = repository;
        this.auctionGuard = auctionGuard;
        this.auctionDirectory = auctionDirectory;
        this.teamDirectory = teamDirectory;
        this.teamPurses = teamPurses;
        this.clock = clock;
    }

    @Transactional
    PlayerResponse retain(String auctionPublicId, String rawTeamId, long actingUserId,
                          RetentionValidator.ValidRetain valid) {
        AuctionRef auction = auctionGuard.lockForAdd(auctionPublicId, actingUserId, ChangeScope.RETENTIONS);
        OptionalInt maxRetained = auctionDirectory.maxRetainedPerTeam(auction.id());
        if (maxRetained.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "RETENTION_NOT_ENABLED",
                    "Retentions are off for this auction; set maxRetainedPerTeam first.");
        }
        long teamId = requireTeam(auction, rawTeamId);
        PlayerRow player = repository.findByAuctionAndId(auction.id(), valid.playerId())
                .orElseThrow(RetentionService::playerNotFound);
        RetentionValidator.validateAtLeastMinBid(valid.price(), auction.minBid());
        if (player.status() != PlayerStatus.AVAILABLE) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_NOT_AVAILABLE",
                    "Only an AVAILABLE player can be retained (current status: " + player.status() + ").")
                    .withProperty("playerStatus", player.status().name());
        }
        int retainedByTeam = repository.countRetainedByTeam(auction.id(), teamId);
        if (retainedByTeam >= maxRetained.getAsInt()) {
            throw new ApiException(HttpStatus.CONFLICT, "RETENTION_LIMIT_REACHED",
                    "Team has already retained " + retainedByTeam + " of " + maxRetained.getAsInt() + " players.")
                    .withProperty("retainedPlayers", retainedByTeam)
                    .withProperty("maxRetainedPerTeam", maxRetained.getAsInt());
        }

        requireCaptaincyFree(auction, teamId, player.id(), valid.captaincy());

        TeamPurse purse = teamPurses.recordPurchase(auction.id(), teamId, valid.price());
        requireMinimumSquadAffordable(auction, teamId, purse);
        Instant now = nowMicros();
        if (repository.retain(auction.id(), player.id(), teamId, valid.price(), now) == 0) {
            // Not reachable while the auction row is locked FOR UPDATE; kept as a safety net.
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_NOT_AVAILABLE", "Player is no longer AVAILABLE.");
        }
        if (valid.captaincy() != null) {
            repository.setCaptaincy(auction.id(), player.id(), teamId, valid.captaincy(), now);
        }
        FinalLog.event("domain", "player.retained",
                "playerId=" + player.id() + " teamId=" + teamId + " price=" + valid.price());
        return reload(auction, player.id());
    }

    @Transactional
    PlayerResponse change(String auctionPublicId, String rawTeamId, String rawPlayerId, long actingUserId,
                          RetentionValidator.ValidChange valid) {
        AuctionRef auction = auctionGuard.lockForAdd(auctionPublicId, actingUserId, ChangeScope.RETENTIONS);
        long teamId = requireTeam(auction, rawTeamId);
        PlayerRow player = requireRetainedBy(auction, teamId, rawPlayerId);
        RetentionValidator.validateAtLeastMinBid(valid.price(), auction.minBid());
        if (valid.captaincyPresent()) {
            requireCaptaincyFree(auction, teamId, player.id(), valid.captaincy());
        }

        long oldPrice = player.soldPrice();
        teamPurses.refundPurchase(auction.id(), teamId, oldPrice);
        TeamPurse purse = teamPurses.recordPurchase(auction.id(), teamId, valid.price());
        requireMinimumSquadAffordable(auction, teamId, purse);
        repository.changeRetainedPrice(auction.id(), player.id(), teamId, valid.price(), nowMicros());
        if (valid.captaincyPresent() && valid.captaincy() != player.captaincy()) {
            repository.setCaptaincy(auction.id(), player.id(), teamId, valid.captaincy(), nowMicros());
        }
        FinalLog.event("domain", "player.retained.changed",
                "playerId=" + player.id() + " teamId=" + teamId + " oldPrice=" + oldPrice + " price=" + valid.price());
        return reload(auction, player.id());
    }

    @Transactional
    void release(String auctionPublicId, String rawTeamId, String rawPlayerId, long actingUserId) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.RETENTIONS);
        long teamId = requireTeam(auction, rawTeamId);
        PlayerRow player = requireRetainedBy(auction, teamId, rawPlayerId);

        teamPurses.refundPurchase(auction.id(), teamId, player.soldPrice());
        if (repository.release(auction.id(), player.id(), teamId, nowMicros()) == 0) {
            throw playerNotFound();
        }
        FinalLog.event("domain", "player.released",
                "playerId=" + player.id() + " teamId=" + teamId + " price=" + player.soldPrice());
    }

    /** FEAT-028 BR-3: a team has at most one captain and one vice-captain; the player itself does not count. */
    private void requireCaptaincyFree(AuctionRef auction, long teamId, long playerId, Captaincy captaincy) {
        if (captaincy == null) {
            return;
        }
        repository.findCaptaincyHolder(auction.id(), teamId, captaincy)
                .filter(holder -> holder != playerId)
                .ifPresent(holder -> {
                    throw new ApiException(HttpStatus.CONFLICT, "CAPTAINCY_TAKEN",
                            "Team already has a " + (captaincy == Captaincy.CAPTAIN ? "captain" : "vice-captain")
                                    + ".").withProperty("captaincy", captaincy.name());
                });
    }

    /**
     * BR-4: after the price is taken the team must still afford its remaining minimum squad at {@code minBid}
     * each; otherwise 409 {@code PURSE_CHECK_FAILED} and the whole transaction rolls back.
     */
    private void requireMinimumSquadAffordable(AuctionRef auction, long teamId, TeamPurse purse) {
        int minPlayers = auctionDirectory.bidRules(auction.id()).minPlayersPerTeam();
        long stillNeeded = Math.max(0, minPlayers - purse.squadSize());
        if (purse.remaining() < Math.multiplyExact(stillNeeded, auction.minBid())) {
            throw new PurseCheckFailedException(teamId);
        }
    }

    private long requireTeam(AuctionRef auction, String rawTeamId) {
        Long teamId = PlayerValidator.parsePositiveId(rawTeamId);
        if (teamId == null || teamDirectory.findById(auction.id(), teamId).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TEAM_NOT_FOUND", "Team not found.");
        }
        return teamId;
    }

    private PlayerRow requireRetainedBy(AuctionRef auction, long teamId, String rawPlayerId) {
        Long playerId = PlayerValidator.parsePositiveId(rawPlayerId);
        if (playerId == null) {
            throw playerNotFound();
        }
        return repository.findByAuctionAndId(auction.id(), playerId)
                .filter(row -> row.retained() && row.soldTeamId() != null && row.soldTeamId() == teamId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND",
                        "This team has no retained player with that id."));
    }

    private PlayerResponse reload(AuctionRef auction, long playerId) {
        return repository.findByAuctionAndId(auction.id(), playerId).orElseThrow()
                .toResponse(auction.publicId(), true);
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ApiException playerNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found.");
    }
}
