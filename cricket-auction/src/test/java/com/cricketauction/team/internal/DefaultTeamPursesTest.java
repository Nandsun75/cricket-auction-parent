package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DefaultTeamPursesTest {

    private static final long AUCTION_ID = 10L;
    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

    @Mock
    TeamRepository repository;
    @Mock
    AuctionDirectory auctionDirectory;

    DefaultTeamPurses purses;

    @BeforeEach
    void setUp() {
        purses = new DefaultTeamPurses(repository, auctionDirectory, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void recordPurchaseUpdatesPurseAndReturnsSnapshot() {
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(liveAuction(100_000L, 3));
        when(repository.recordPurchase(AUCTION_ID, 7L, 25_000L, 100_000L, 3, NOW))
                .thenReturn(Optional.of(new TeamRepository.PurchaseResult(25_000L, 1)));

        TeamPurse result = purses.recordPurchase(AUCTION_ID, 7L, 25_000L);

        assertThat(result).isEqualTo(new TeamPurse(100_000L, 25_000L, 75_000L, 1, 3));
    }

    @Test
    void recordPurchaseRejectsNegativePriceBeforeTouchingDb() {
        assertThatThrownBy(() -> purses.recordPurchase(AUCTION_ID, 7L, -1L))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(auctionDirectory, repository);
    }

    @Test
    void recordPurchaseThrowsPurseCheckFailedWhenPriceExceedsBudgetOrUpdateReturnsEmpty() {
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(liveAuction(100_000L, 3));

        assertThatThrownBy(() -> purses.recordPurchase(AUCTION_ID, 7L, 100_001L))
                .isInstanceOf(PurseCheckFailedException.class)
                .satisfies(e -> {
                    PurseCheckFailedException ex = (PurseCheckFailedException) e;
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.errorCode()).isEqualTo("PURSE_CHECK_FAILED");
                });
        verify(repository, never()).recordPurchase(anyLong(), anyLong(), anyLong(), anyLong(), anyInt(), any());

        when(repository.recordPurchase(AUCTION_ID, 7L, 50_000L, 100_000L, 3, NOW)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> purses.recordPurchase(AUCTION_ID, 7L, 50_000L))
                .isInstanceOf(PurseCheckFailedException.class)
                .extracting("errorCode").isEqualTo("PURSE_CHECK_FAILED");
    }

    @Test
    void pursesOfReturnsEmptyListWhenNoTeamsAndOrdersTeamsById() {
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(liveAuction(100_000L, 3));
        when(repository.findByAuctionIdOrderByIdAsc(AUCTION_ID))
                .thenReturn(List.of())
                .thenReturn(List.of(
                        new TeamRow(1L, AUCTION_ID, "Hawks", 201L, OwnerStatus.ACCEPTED, NOW,
                                "teams/10/1/a.png", "image/png", 30_000L, 1, 2L, NOW, NOW),
                        new TeamRow(2L, AUCTION_ID, "Kings", 202L, OwnerStatus.ACCEPTED, NOW,
                                null, null, 0L, 0, 1L, NOW, NOW)));

        assertThat(purses.pursesOf(AUCTION_ID)).isEmpty();
        assertThat(purses.pursesOf(AUCTION_ID)).containsExactly(
                new TeamPurseSummary(1L, "Hawks", "/api/v1/auctions/" + PUBLIC_ID + "/teams/1/logo",
                        201L, 70_000L, 1, 3),
                new TeamPurseSummary(2L, "Kings", null, 202L, 100_000L, 0, 3));
    }

    @Test
    void refundPurchaseGivesThePriceAndTheSquadPlaceBack() {
        // FEAT-027: changing or releasing a retained player refunds its price (ADR-0027).
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(liveAuction(100_000L, 3));
        when(repository.refundPurchase(AUCTION_ID, 7L, 20_000L, NOW))
                .thenReturn(Optional.of(new TeamRepository.PurchaseResult(5_000L, 1)));

        TeamPurse result = purses.refundPurchase(AUCTION_ID, 7L, 20_000L);

        assertThat(result).isEqualTo(new TeamPurse(100_000L, 5_000L, 95_000L, 1, 3));
    }

    @Test
    void refundPurchaseRejectsNegativePriceAndFailsLoudlyWhenNothingToRefund() {
        assertThatThrownBy(() -> purses.refundPurchase(AUCTION_ID, 7L, -1L))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(auctionDirectory, repository);

        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(liveAuction(100_000L, 3));
        when(repository.refundPurchase(AUCTION_ID, 7L, 20_000L, NOW)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> purses.refundPurchase(AUCTION_ID, 7L, 20_000L))
                .isInstanceOf(IllegalStateException.class);
    }

    private static AuctionRef liveAuction(long budget, int maxPlayers) {
        return new AuctionRef(AUCTION_ID, PUBLIC_ID, 100L, AuctionStatus.LIVE, 1_000L, budget, maxPlayers);
    }
}
