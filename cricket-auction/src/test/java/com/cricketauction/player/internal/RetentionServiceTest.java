package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurses;
import com.cricketauction.team.TeamSummary;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

/** FEAT-027 BR-2..BR-7 and AC-2..AC-8: retain, change and release through the team purse. */
@ExtendWith(MockitoExtension.class)
class RetentionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final long AUCTION_ID = 1L;
    private static final long OWNER = 42L;
    private static final long TEAM = 7L;
    private static final long PLAYER = 11L;
    /** minBid 1,000; budget 100,000; max 5 players per team. */
    private static final AuctionRef AUCTION =
            new AuctionRef(AUCTION_ID, PUBLIC_ID, OWNER, AuctionStatus.DRAFT, 1_000L, 100_000L, 5);

    @Mock
    PlayerRepository repository;
    @Mock
    AuctionGuard guard;
    @Mock
    AuctionDirectory auctionDirectory;
    @Mock
    TeamDirectory teamDirectory;
    @Mock
    TeamPurses teamPurses;

    RetentionService service;

    @BeforeEach
    void setUp() {
        service = new RetentionService(repository, guard, auctionDirectory, teamDirectory, teamPurses,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void retainDebitsThePurseAndMarksThePlayerSoldAndRetained() {
        givenRetainReady(3, 0);
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 20_000L))
                .thenReturn(TeamPurse.of(100_000L, 20_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));
        when(repository.retain(AUCTION_ID, PLAYER, TEAM, 20_000L, NOW)).thenReturn(1);
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER))
                .thenReturn(Optional.of(available()), Optional.of(retained(20_000L)));

        PlayerResponse response = service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 20_000L));

        PlayerResponse.Owner owner = (PlayerResponse.Owner) response;
        assertThat(owner.status()).isEqualTo(PlayerStatus.SOLD);
        assertThat(owner.retained()).isTrue();
        assertThat(owner.captaincy()).isEqualTo(Captaincy.RETAINED);
        assertThat(owner.soldPrice()).isEqualTo(20_000L);
        assertThat(owner.soldTeamId()).isEqualTo(TEAM);
        InOrder order = inOrder(guard, teamPurses, repository);
        order.verify(guard).lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS);
        order.verify(teamPurses).recordPurchase(AUCTION_ID, TEAM, 20_000L);
        order.verify(repository).retain(AUCTION_ID, PLAYER, TEAM, 20_000L, NOW);
    }

    @Test
    void retainWithRetentionsOffIs409RetentionNotEnabledBeforeAnyLookup() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(auctionDirectory.maxRetainedPerTeam(AUCTION_ID)).thenReturn(OptionalInt.empty());

        assertApiError(() -> service.retain(PUBLIC_ID, "abc", OWNER, new RetentionValidator.ValidRetain(PLAYER, 2_000L)),
                HttpStatus.CONFLICT, "RETENTION_NOT_ENABLED");
        verifyNoInteractions(teamDirectory, repository, teamPurses);
    }

    @Test
    void unknownTeamOrPlayerIs404() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(auctionDirectory.maxRetainedPerTeam(AUCTION_ID)).thenReturn(OptionalInt.of(3));

        assertApiError(() -> service.retain(PUBLIC_ID, "x1", OWNER, new RetentionValidator.ValidRetain(PLAYER, 2_000L)),
                HttpStatus.NOT_FOUND, "TEAM_NOT_FOUND");
        when(teamDirectory.findById(AUCTION_ID, 99L)).thenReturn(Optional.empty());
        assertApiError(() -> service.retain(PUBLIC_ID, "99", OWNER, new RetentionValidator.ValidRetain(PLAYER, 2_000L)),
                HttpStatus.NOT_FOUND, "TEAM_NOT_FOUND");

        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, 404L)).thenReturn(Optional.empty());
        assertApiError(() -> service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(404L, 2_000L)),
                HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND");
        verifyNoInteractions(teamPurses);
    }

    @Test
    void priceBelowMinBidIs400ValidationFailed() {
        givenRetainReady(3, null);
        assertApiError(() -> service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 500L)),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        verifyNoInteractions(teamPurses);
    }

    @Test
    void playerThatIsNotAvailableIs409PlayerNotAvailable() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(auctionDirectory.maxRetainedPerTeam(AUCTION_ID)).thenReturn(OptionalInt.of(3));
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER)).thenReturn(Optional.of(retained(20_000L)));

        ApiException e = assertApiError(
                () -> service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 2_000L)),
                HttpStatus.CONFLICT, "PLAYER_NOT_AVAILABLE");
        assertThat(e.properties()).containsEntry("playerStatus", "SOLD");
        verifyNoInteractions(teamPurses);
    }

    @Test
    void teamAtItsLimitIs409RetentionLimitReached() {
        givenRetainReady(3, 3);
        ApiException e = assertApiError(
                () -> service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 2_000L)),
                HttpStatus.CONFLICT, "RETENTION_LIMIT_REACHED");
        assertThat(e.properties()).containsEntry("retainedPlayers", 3).containsEntry("maxRetainedPerTeam", 3);
        verifyNoInteractions(teamPurses);
    }

    @Test
    void purseRefusalPropagatesAndThePlayerIsNotTouched() {
        givenRetainReady(3, 0);
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 200_000L)).thenThrow(new PurseCheckFailedException(TEAM));

        assertApiError(() -> service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 200_000L)),
                HttpStatus.CONFLICT, "PURSE_CHECK_FAILED");
        verify(repository, never()).retain(anyLong(), anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void priceThatLeavesTooLittleForTheMinimumSquadIs409PurseCheckFailed() {
        givenRetainReady(3, 0);
        // min 3 players at 1,000: after the first at 99,000 only 1,000 is left but 2 more players need 2,000.
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 90_000L))
                .thenReturn(TeamPurse.of(100_000L, 99_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));

        assertApiError(() -> service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 90_000L)),
                HttpStatus.CONFLICT, "PURSE_CHECK_FAILED");
        verify(repository, never()).retain(anyLong(), anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void exactlyEnoughLeftForTheMinimumSquadIsAccepted() {
        givenRetainReady(3, 0);
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 90_000L))
                .thenReturn(TeamPurse.of(100_000L, 98_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));
        when(repository.retain(AUCTION_ID, PLAYER, TEAM, 90_000L, NOW)).thenReturn(1);
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER))
                .thenReturn(Optional.of(available()), Optional.of(retained(90_000L)));

        assertThat(service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 90_000L)))
                .isNotNull();
    }

    @Test
    void changeRefundsTheOldPriceAndTakesTheNewOne() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER))
                .thenReturn(Optional.of(retained(20_000L)), Optional.of(retained(30_000L)));
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 30_000L))
                .thenReturn(TeamPurse.of(100_000L, 30_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));

        PlayerResponse response = service.change(PUBLIC_ID, "7", "11", OWNER, new RetentionValidator.ValidChange(30_000L));

        assertThat(((PlayerResponse.Owner) response).soldPrice()).isEqualTo(30_000L);
        InOrder order = inOrder(teamPurses, repository);
        order.verify(teamPurses).refundPurchase(AUCTION_ID, TEAM, 20_000L);
        order.verify(teamPurses).recordPurchase(AUCTION_ID, TEAM, 30_000L);
        order.verify(repository).changeRetainedPrice(AUCTION_ID, PLAYER, TEAM, 30_000L, NOW);
    }

    @Test
    void changeOrReleaseOfAPlayerNotRetainedByThatTeamIs404() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(guard.lockForChange(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER)).thenReturn(Optional.of(available()));

        assertApiError(() -> service.change(PUBLIC_ID, "7", "11", OWNER, new RetentionValidator.ValidChange(2_000L)),
                HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND");
        assertApiError(() -> service.release(PUBLIC_ID, "7", "11", OWNER), HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND");
        assertApiError(() -> service.release(PUBLIC_ID, "7", "-3", OWNER), HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND");
        verifyNoInteractions(teamPurses);
    }

    @Test
    void releaseRefundsTheFullPriceAndMakesThePlayerAvailable() {
        when(guard.lockForChange(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER)).thenReturn(Optional.of(retained(20_000L)));
        when(repository.release(AUCTION_ID, PLAYER, TEAM, NOW)).thenReturn(1);

        service.release(PUBLIC_ID, "7", "11", OWNER);

        InOrder order = inOrder(teamPurses, repository);
        order.verify(teamPurses).refundPurchase(AUCTION_ID, TEAM, 20_000L);
        order.verify(repository).release(AUCTION_ID, PLAYER, TEAM, NOW);
    }

    @Test
    void lockedAuctionErrorFromTheGuardStopsEverything() {
        when(guard.lockForChange(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "AUCTION_LOCKED", "locked"));
        assertApiError(() -> service.release(PUBLIC_ID, "7", "11", OWNER), HttpStatus.CONFLICT, "AUCTION_LOCKED");
        verifyNoInteractions(repository, teamPurses, teamDirectory);
    }

    @Test
    void retainAsCaptainSetsTheCaptaincyAfterThePurseIsTaken() {
        givenRetainReady(3, 0);
        when(repository.findCaptaincyHolder(AUCTION_ID, TEAM, Captaincy.CAPTAIN)).thenReturn(Optional.empty());
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 20_000L))
                .thenReturn(TeamPurse.of(100_000L, 20_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));
        when(repository.retain(AUCTION_ID, PLAYER, TEAM, 20_000L, NOW)).thenReturn(1);

        service.retain(PUBLIC_ID, "7", OWNER, new RetentionValidator.ValidRetain(PLAYER, 20_000L, Captaincy.CAPTAIN));

        InOrder order = inOrder(repository);
        order.verify(repository).retain(AUCTION_ID, PLAYER, TEAM, 20_000L, NOW);
        order.verify(repository).setCaptaincy(AUCTION_ID, PLAYER, TEAM, Captaincy.CAPTAIN, NOW);
    }

    @Test
    void retainAsCaptainWhenTheTeamHasOneIs409CaptaincyTakenAndWritesNothing() {
        givenRetainReady(3, 0);
        when(repository.findCaptaincyHolder(AUCTION_ID, TEAM, Captaincy.CAPTAIN)).thenReturn(Optional.of(99L));

        assertApiError(() -> service.retain(PUBLIC_ID, "7", OWNER,
                new RetentionValidator.ValidRetain(PLAYER, 20_000L, Captaincy.CAPTAIN)),
                HttpStatus.CONFLICT, "CAPTAINCY_TAKEN");
        verifyNoInteractions(teamPurses);
        verify(repository, never()).retain(anyLong(), anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void changeMayKeepTheRoleThePlayerAlreadyHoldsButNotTakeAnotherPlayersRole() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER))
                .thenReturn(Optional.of(retainedAs(20_000L, Captaincy.CAPTAIN)));
        when(repository.findCaptaincyHolder(AUCTION_ID, TEAM, Captaincy.CAPTAIN)).thenReturn(Optional.of(PLAYER));
        when(repository.findCaptaincyHolder(AUCTION_ID, TEAM, Captaincy.VICE_CAPTAIN)).thenReturn(Optional.of(99L));
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 30_000L))
                .thenReturn(TeamPurse.of(100_000L, 30_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));

        service.change(PUBLIC_ID, "7", "11", OWNER,
                new RetentionValidator.ValidChange(30_000L, Captaincy.CAPTAIN));
        verify(repository, never()).setCaptaincy(anyLong(), anyLong(), anyLong(), any(), any());

        assertApiError(() -> service.change(PUBLIC_ID, "7", "11", OWNER,
                new RetentionValidator.ValidChange(30_000L, Captaincy.VICE_CAPTAIN)),
                HttpStatus.CONFLICT, "CAPTAINCY_TAKEN");
    }

    @Test
    void changeWithoutTheCaptaincyKeyKeepsTheBadgeAndSkipsTheTakenCheck() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER))
                .thenReturn(Optional.of(retainedAs(20_000L, Captaincy.CAPTAIN)));
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 30_000L))
                .thenReturn(TeamPurse.of(100_000L, 30_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));

        service.change(PUBLIC_ID, "7", "11", OWNER, new RetentionValidator.ValidChange(30_000L, null, false));

        verify(repository, never()).setCaptaincy(anyLong(), anyLong(), anyLong(), any(), any());
        verify(repository, never()).findCaptaincyHolder(anyLong(), anyLong(), any());
    }

    @Test
    void changeToNullClearsTheCaptaincy() {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER))
                .thenReturn(Optional.of(retainedAs(20_000L, Captaincy.CAPTAIN)));
        when(teamPurses.recordPurchase(AUCTION_ID, TEAM, 20_000L))
                .thenReturn(TeamPurse.of(100_000L, 20_000L, 1, 5));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules(3));

        service.change(PUBLIC_ID, "7", "11", OWNER, new RetentionValidator.ValidChange(20_000L, null));

        verify(repository).setCaptaincy(AUCTION_ID, PLAYER, TEAM, null, NOW);
    }

    private void givenRetainReady(int maxRetained, Integer alreadyRetained) {
        when(guard.lockForAdd(PUBLIC_ID, OWNER, ChangeScope.RETENTIONS)).thenReturn(AUCTION);
        when(auctionDirectory.maxRetainedPerTeam(AUCTION_ID)).thenReturn(OptionalInt.of(maxRetained));
        when(teamDirectory.findById(AUCTION_ID, TEAM)).thenReturn(Optional.of(team()));
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER)).thenReturn(Optional.of(available()));
        if (alreadyRetained != null) {
            when(repository.countRetainedByTeam(AUCTION_ID, TEAM)).thenReturn(alreadyRetained);
        }
    }

    private static BidRules rules(int minPlayers) {
        return new BidRules(1_000L, 500L, minPlayers, 5, List.of());
    }

    private static TeamSummary team() {
        return new TeamSummary(TEAM, "Hawks", null, 300L, OwnerStatus.ACCEPTED);
    }

    private static PlayerRow available() {
        return new PlayerRow(PLAYER, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, null, null,
                PlayerStatus.AVAILABLE, null, null, null, null, null, 0L, NOW, NOW);
    }

    private static PlayerRow retainedAs(long price, Captaincy captaincy) {
        return new PlayerRow(PLAYER, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, null, null,
                PlayerStatus.SOLD, null, null, price, TEAM, NOW, 1L, NOW, NOW, true, captaincy);
    }

    private static PlayerRow retained(long price) {
        return new PlayerRow(PLAYER, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, null, null,
                PlayerStatus.SOLD, null, null, price, TEAM, NOW, 1L, NOW, NOW, true, null);
    }

    private static ApiException assertApiError(Runnable call, HttpStatus status, String errorCode) {
        try {
            call.run();
        } catch (ApiException e) {
            assertThat(e.status()).isEqualTo(status);
            assertThat(e.errorCode()).isEqualTo(errorCode);
            return e;
        }
        throw new AssertionError("expected " + errorCode);
    }
}
