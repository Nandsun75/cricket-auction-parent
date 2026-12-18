package com.cricketauction.bidding.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds the public player card of a completed auction (FEAT-020).
 * <p>
 * Check order (BR-7): 404 {@code AUCTION_NOT_FOUND} → 409 {@code AUCTION_NOT_COMPLETED} → 404 {@code PLAYER_NOT_FOUND};
 * the 401 for an invalid token sent happens earlier, in the security filter chain.
 * Reads go through the public APIs of {@code auction}, {@code player} and {@code team} (ADR-0004);
 * only {@code bidding_lot} / {@code bidding_bid} are read directly.
 */
@Service
class PlayerCardService {

    /** A positive whole number without sign or leading zeros, at most 18 digits (always fits a {@code long}). */
    private static final Pattern PLAYER_ID = Pattern.compile("[1-9][0-9]{0,17}");

    private final AuctionDirectory auctionDirectory;
    private final PlayerLots playerLots;
    private final TeamDirectory teamDirectory;
    private final BiddingRepository repository;

    PlayerCardService(
            AuctionDirectory auctionDirectory,
            PlayerLots playerLots,
            TeamDirectory teamDirectory,
            BiddingRepository repository) {
        this.auctionDirectory = auctionDirectory;
        this.playerLots = playerLots;
        this.teamDirectory = teamDirectory;
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    PlayerCardResponse card(String auctionPublicId, String rawPlayerId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        if (auction.status() != AuctionStatus.COMPLETED) {
            throw new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_COMPLETED",
                    "Results are available after the auction is completed.");
        }
        long playerId = parsePlayerId(rawPlayerId);
        PlayerLot player = playerLots.findById(auction.id(), playerId).orElseThrow(PlayerCardService::playerNotFound);
        String photoUrl = player.hasPhoto()
                ? "/api/v1/auctions/" + auction.publicId() + "/players/" + player.id() + "/photo"
                : null;
        if (player.status() == PlayerStatus.SOLD) {
            return player.retained()
                    ? retainedCard(auction, player, photoUrl)
                    : soldCard(auction, player, photoUrl);
        }
        return unsoldCard(auction, player, photoUrl);
    }

    /** A retained player was sold before the auction started: no lot, no bids (FEAT-027 BR-10, ADR-0027). */
    private PlayerCardResponse retainedCard(AuctionRef auction, PlayerLot player, String photoUrl) {
        long openingPrice = auctionDirectory.bidRules(auction.id()).openingBid(player.basePrice());
        TeamSummary soldTeam = team(teamDirectory.findAll(auction.id()), player.soldTeamId(), auction.id());
        return new PlayerCardResponse(
                player.id(),
                player.firstName(),
                player.lastName(),
                player.role(),
                photoUrl,
                player.basePrice(),
                openingPrice,
                PlayerCardResponse.SOLD,
                player.soldPrice(),
                new PlayerCardResponse.SoldTeam(soldTeam.id(), soldTeam.name(), soldTeam.logoUrl()),
                0,
                List.of(),
                true,
                player.captaincy());
    }

    private PlayerCardResponse soldCard(AuctionRef auction, PlayerLot player, String photoUrl) {
        StoredLot lot = repository.findLot(auction.id(), player.id())
                .orElseThrow(() -> new IllegalStateException(
                        "Missing saved lot for SOLD player " + player.id() + " of auction " + auction.id()));
        List<StoredBid> bids = repository.findBids(auction.id(), player.id());
        if (bids.isEmpty()) {
            throw new IllegalStateException(
                    "Missing saved bids for SOLD player " + player.id() + " of auction " + auction.id());
        }
        Map<Long, TeamSummary> teams = teamDirectory.findAll(auction.id());

        List<PlayerCardResponse.HistoryEntry> history = new ArrayList<>(bids.size() + 1);
        history.add(new PlayerCardResponse.LotOpened(lot.openedAt(), lot.openingPrice()));
        for (StoredBid bid : bids) {
            TeamSummary team = team(teams, bid.teamId(), auction.id());
            history.add(new PlayerCardResponse.Bid(
                    bid.seq(), new PlayerCardResponse.BidTeam(team.id(), team.name()), bid.amount(), bid.placedAt()));
        }
        TeamSummary soldTeam = team(teams, player.soldTeamId(), auction.id());
        return new PlayerCardResponse(
                player.id(),
                player.firstName(),
                player.lastName(),
                player.role(),
                photoUrl,
                player.basePrice(),
                lot.openingPrice(),
                PlayerCardResponse.SOLD,
                player.soldPrice(),
                new PlayerCardResponse.SoldTeam(soldTeam.id(), soldTeam.name(), soldTeam.logoUrl()),
                bids.size(),
                history);
    }

    private PlayerCardResponse unsoldCard(AuctionRef auction, PlayerLot player, String photoUrl) {
        long openingPrice = auctionDirectory.bidRules(auction.id()).openingBid(player.basePrice());
        return new PlayerCardResponse(
                player.id(),
                player.firstName(),
                player.lastName(),
                player.role(),
                photoUrl,
                player.basePrice(),
                openingPrice,
                PlayerCardResponse.UNSOLD,
                null,
                null,
                0,
                List.of());
    }

    static long parsePlayerId(String raw) {
        if (raw == null || !PLAYER_ID.matcher(raw).matches()) {
            throw playerNotFound();
        }
        return Long.parseLong(raw);
    }

    private static TeamSummary team(Map<Long, TeamSummary> teams, Long teamId, long auctionId) {
        TeamSummary team = teamId == null ? null : teams.get(teamId);
        if (team == null) {
            throw new IllegalStateException("Missing team " + teamId + " for auction " + auctionId);
        }
        return team;
    }

    private static ApiException playerNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found.");
    }
}
