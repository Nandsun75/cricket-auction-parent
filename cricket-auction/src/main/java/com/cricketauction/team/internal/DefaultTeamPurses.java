package com.cricketauction.team.internal;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@link TeamPurses} implementation for {@code bidding} (FEAT-006 BR-3, BR-5) and retentions (FEAT-027). */
@Service
class DefaultTeamPurses implements TeamPurses {

    private final TeamRepository repository;
    private final AuctionDirectory auctionDirectory;
    private final Clock clock;

    DefaultTeamPurses(TeamRepository repository, AuctionDirectory auctionDirectory, Clock clock) {
        this.repository = repository;
        this.auctionDirectory = auctionDirectory;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TeamPurse recordPurchase(long auctionId, long teamId, long price) {
        if (price < 0) {
            throw new IllegalArgumentException("Purchase price must not be negative: " + price);
        }
        AuctionRef auction = auctionDirectory.findById(auctionId);
        if (price > auction.budgetPerTeam()) {
            throw new PurseCheckFailedException(teamId);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        TeamRepository.PurchaseResult updated = repository.recordPurchase(
                        auctionId,
                        teamId,
                        price,
                        auction.budgetPerTeam(),
                        auction.maxPlayersPerTeam(),
                        now)
                .orElseThrow(() -> new PurseCheckFailedException(teamId));
        FinalLog.event("domain", "team.purchase.recorded",
                "auctionId=" + auction.publicId() + " teamId=" + teamId + " price=" + price);
        return TeamPurse.of(
                auction.budgetPerTeam(),
                updated.spent(),
                updated.squadSize(),
                auction.maxPlayersPerTeam());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TeamPurse refundPurchase(long auctionId, long teamId, long price) {
        if (price < 0) {
            throw new IllegalArgumentException("Refund price must not be negative: " + price);
        }
        AuctionRef auction = auctionDirectory.findById(auctionId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        TeamRepository.PurchaseResult updated = repository.refundPurchase(auctionId, teamId, price, now)
                .orElseThrow(() -> new IllegalStateException(
                        "Team " + teamId + " of auction " + auctionId + " holds no purchase of " + price));
        FinalLog.event("domain", "team.purchase.refunded",
                "auctionId=" + auction.publicId() + " teamId=" + teamId + " price=" + price);
        return TeamPurse.of(
                auction.budgetPerTeam(),
                updated.spent(),
                updated.squadSize(),
                auction.maxPlayersPerTeam());
    }

    @Override
    @Transactional(readOnly = true)
    public List<TeamPurseSummary> pursesOf(long auctionId) {
        AuctionRef auction = auctionDirectory.findById(auctionId);
        List<TeamRow> rows = repository.findByAuctionIdOrderByIdAsc(auctionId);
        if (rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .map(row -> row.toPurseSummary(
                        auction.publicId(),
                        auction.budgetPerTeam(),
                        auction.maxPlayersPerTeam()))
                .toList();
    }
}
