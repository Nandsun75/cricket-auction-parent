package com.cricketauction.player.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only results views for completed auctions: MVP ranking and all-players results (FEAT-015).
 * Retained players are in the all-players list with {@code retained: true} and left out of the MVP (FEAT-027 BR-10).
 */
@Service
class AuctionResultsService {

    private final PlayerRepository repository;
    private final AuctionDirectory auctionDirectory;
    private final TeamDirectory teamDirectory;

    AuctionResultsService(
            PlayerRepository repository,
            AuctionDirectory auctionDirectory,
            TeamDirectory teamDirectory) {
        this.repository = repository;
        this.auctionDirectory = auctionDirectory;
        this.teamDirectory = teamDirectory;
    }

    @Transactional(readOnly = true)
    ResultsPageResponse<MvpResultItem> mvp(String auctionPublicId, PlayerValidator.PageQuery query) {
        AuctionRef auction = requireCompletedAuction(auctionPublicId);
        long total = repository.countSoldByAuction(auction.id());
        long offset = (long) query.page() * query.size();
        if (total == 0L || offset >= total) {
            return new ResultsPageResponse<>(List.of(), query.page(), query.size(), total);
        }

        List<PlayerRow> rows = repository.findMvpPage(auction.id(), query.size(), offset);
        Map<Long, TeamSummary> teams = teamDirectory.findAll(auction.id());
        List<MvpResultItem> items = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            PlayerRow row = rows.get(i);
            items.add(new MvpResultItem(
                    offset + i + 1L,
                    row.id(),
                    row.firstName(),
                    row.lastName(),
                    row.role(),
                    row.photoUrl(auction.publicId()),
                    row.soldPrice(),
                    resolveTeam(teams, row.soldTeamId(), auction.id())));
        }
        return new ResultsPageResponse<>(List.copyOf(items), query.page(), query.size(), total);
    }

    @Transactional(readOnly = true)
    ResultsPageResponse<PlayerResultItem> players(String auctionPublicId, PlayerValidator.PageQuery query) {
        AuctionRef auction = requireCompletedAuction(auctionPublicId);
        long total = repository.countByAuction(auction.id());
        long offset = (long) query.page() * query.size();
        if (total == 0L || offset >= total) {
            return new ResultsPageResponse<>(List.of(), query.page(), query.size(), total);
        }

        List<PlayerRow> rows = repository.findPlayersPage(auction.id(), query.size(), offset);
        boolean hasSold = rows.stream().anyMatch(row -> row.status() == PlayerStatus.SOLD);
        Map<Long, TeamSummary> teams = hasSold ? teamDirectory.findAll(auction.id()) : Map.of();

        List<PlayerResultItem> items = rows.stream()
                .map(row -> toPlayerResultItem(auction, row, teams))
                .toList();
        return new ResultsPageResponse<>(items, query.page(), query.size(), total);
    }

    private AuctionRef requireCompletedAuction(String auctionPublicId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        if (auction.status() != AuctionStatus.COMPLETED) {
            throw new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_COMPLETED",
                    "Results are available after the auction is completed.");
        }
        return auction;
    }

    private static PlayerResultItem toPlayerResultItem(
            AuctionRef auction, PlayerRow row, Map<Long, TeamSummary> teams) {
        boolean sold = row.status() == PlayerStatus.SOLD;
        return new PlayerResultItem(
                row.id(),
                row.firstName(),
                row.lastName(),
                row.role(),
                row.photoUrl(auction.publicId()),
                sold ? "SOLD" : "UNSOLD",
                sold ? row.soldPrice() : null,
                sold ? resolveTeam(teams, row.soldTeamId(), auction.id()) : null,
                row.retained(),
                Captaincy.shown(row.retained(), row.captaincy()));
    }

    private static SoldTeamItem resolveTeam(Map<Long, TeamSummary> teams, Long teamId, long auctionId) {
        TeamSummary team = teamId == null ? null : teams.get(teamId);
        if (team == null) {
            throw new IllegalStateException("Missing sold team " + teamId + " for auction " + auctionId);
        }
        return SoldTeamItem.from(team);
    }
}
