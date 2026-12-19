package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionCompleted;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.ChosenPutUp;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
class LiveLotServiceTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final long AUCTION_ID = 10L;
    private static final long OWNER_ID = 100L;
    private static final Instant NOW = Instant.parse("2026-12-20T13:45:00Z");

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Mock
    AuctionDirectory auctionDirectory;

    @Mock
    AuctionGuard auctionGuard;

    @Mock
    PlayerLots playerLots;

    @Mock
    TeamPurses teamPurses;

    LiveAuctionStore store;
    LiveSseHub sseHub;
    LiveLotService service;

    @BeforeEach
    void setUp() {
        store = new LiveAuctionStore();
        TransactionTemplate tx = new TransactionTemplate(new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        });
        sseHub = new LiveSseHub(new LiveSseProperties(null, 0, 0));
        LiveStateLoader stateLoader = new LiveStateLoader(
                auctionDirectory,
                playerLots,
                teamPurses,
                store,
                sseHub,
                Clock.fixed(NOW, ZoneOffset.UTC));
        service = new LiveLotService(
                auctionDirectory,
                auctionGuard,
                playerLots,
                teamPurses,
                store,
                stateLoader,
                sseHub,
                tx,
                new BiddingMetrics(meters, sseHub));

        lenient().when(auctionDirectory.bidRules(AUCTION_ID))
                .thenReturn(new BidRules(1_000L, 500L, 3, 4, List.of()));
    }

    @Test
    void rejectsNonOwnerAndNonLiveBeforeReadingLots() {
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);

        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, 999L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).errorCode()).isEqualTo("NOT_AUCTION_OWNER"));

        AuctionRef draft = auction(AuctionStatus.DRAFT);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draft);

        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, OWNER_ID))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("AUCTION_NOT_LIVE");
                    assertThat(api.properties()).doesNotContainKey("state");
                });
    }

    @Test
    void computesMaxBidOnceAtOpenAndUpdatesCanBidDynamicallyWithCurrentBidOptions() {
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(auctionGuard.lockForChange(PUBLIC_ID, OWNER_ID, ChangeScope.LOTS)).thenReturn(live);

        List<TeamPurseSummary> teams = List.of(
                new TeamPurseSummary(1L, "Hawks", null, 201L, 4_000L, 0, 4),
                new TeamPurseSummary(2L, "Kings", null, 202L, 15_000L, 0, 4));
        when(teamPurses.pursesOf(AUCTION_ID)).thenReturn(teams);
        when(playerLots.statusCounts(AUCTION_ID))
                .thenReturn(new PlayerStatusCounts(7, 0, 0, 0))
                .thenReturn(new PlayerStatusCounts(6, 1, 0, 0))
                .thenReturn(new PlayerStatusCounts(7, 1, 0, 0));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.empty());

        PlayerLot p = player(41L, null, true);
        when(playerLots.putUp(AUCTION_ID)).thenReturn(Optional.of(p));
        // 6 AVAILABLE players at opening 1000 -> reserve for k=2 is 2000 -> Hawks maxBid = 2000
        when(playerLots.availableBasePrices(AUCTION_ID))
                .thenReturn(java.util.Arrays.asList(null, null, null, null, null, null));

        LiveStateResponse opened = service.putUp(PUBLIC_ID, OWNER_ID);
        assertThat(opened.lot().player().photoUrl())
                .isEqualTo("/api/v1/auctions/" + PUBLIC_ID + "/players/41/photo");
        assertThat(opened.teams()).extracting(LiveTeamResponse::maxBid).containsExactly(2_000L, 13_000L);
        assertThat(opened.teams()).extracting(LiveTeamResponse::canBid).containsExactly(true, true);

        // Add another AVAILABLE player while lot is open -> counts refresh on GET /live/state, maxBid stays fixed!
        LiveStateResponse afterAdd = service.getLiveState(PUBLIC_ID);
        assertThat(afterAdd.counts().available()).isEqualTo(7);
        assertThat(afterAdd.teams()).extracting(LiveTeamResponse::maxBid).containsExactly(2_000L, 13_000L);
        verify(playerLots, times(1)).availableBasePrices(AUCTION_ID);

        // Simulate bids pushing N above Hawks' maxBid (2000): bid at 2000 -> next options [2500, 3000, 4000]
        store.get(AUCTION_ID).lot().recordBid(2L, 2_000L, NOW.plusSeconds(5));
        assertThatThrownBy(() -> service.markUnsold(
                PUBLIC_ID, OWNER_ID, new LotValidator.ValidUnsold(opened.lot().lotId(), 0L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.errorCode()).isEqualTo("LOT_HAS_BIDS");
                    LiveStateResponse state = (LiveStateResponse) api.properties().get("state");
                    assertThat(state.lot().bids()).hasSize(1);
                    assertThat(state.lot().bids().getFirst().seq()).isEqualTo(1L);
                    assertThat(state.teams().getFirst().maxBid()).isEqualTo(2_000L);
                    assertThat(state.teams().getFirst().canBid()).isFalse();
                });
        assertThat(meters.get(BiddingMetrics.LOTS).tag("event", "opened").counter().count()).isEqualTo(1);
        assertThat(meters.get(BiddingMetrics.LOTS).tag("event", "unsold").counter().count()).isZero();
    }

    @Test
    void draftAndCompletedAreBuiltFromPostgresWithoutCaching() {
        AuctionRef draft = auction(AuctionStatus.DRAFT);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draft);
        when(teamPurses.pursesOf(AUCTION_ID))
                .thenReturn(List.of(new TeamPurseSummary(1L, "Hawks", null, 201L, 15_000L, 0, 4)));
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(7, 0, 0, 0));

        LiveStateResponse draftState = service.getLiveState(PUBLIC_ID);
        assertThat(draftState.auctionStatus()).isEqualTo(AuctionStatus.DRAFT);
        assertThat(draftState.lot()).isNull();
        assertThat(draftState.teams().getFirst().maxBid()).isNull();
        assertThat(draftState.teams().getFirst().canBid()).isNull();
        assertThat(store.get(AUCTION_ID)).isNull();

        AuctionRef completed = auction(AuctionStatus.COMPLETED);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(completed);
        LiveStateResponse completedState = service.getLiveState(PUBLIC_ID);
        assertThat(completedState.auctionStatus()).isEqualTo(AuctionStatus.COMPLETED);
        assertThat(completedState.lot()).isNull();
        assertThat(store.get(AUCTION_ID)).isNull();
        verify(auctionDirectory, never()).bidRules(AUCTION_ID);
    }

    @Test
    void evictsMemoryOnAuctionCompleted() {
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(teamPurses.pursesOf(AUCTION_ID)).thenReturn(List.of());
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(0, 0, 0, 0));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.empty());

        service.getLiveState(PUBLIC_ID);
        assertThat(store.get(AUCTION_ID)).isNotNull();

        store.onAuctionCompleted(new AuctionCompleted(AUCTION_ID, NOW, NOW.plusSeconds(60)));
        assertThat(store.get(AUCTION_ID)).isNull();
    }

    @Test
    void restartsInBiddingPlayerWhenMemoryEmpty() {
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(teamPurses.pursesOf(AUCTION_ID))
                .thenReturn(List.of(new TeamPurseSummary(1L, "Hawks", null, 201L, 15_000L, 0, 4)));
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(5, 1, 0, 1));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.of(player(42L, 3_000L, false)));
        when(playerLots.availableBasePrices(AUCTION_ID)).thenReturn(List.of(3_000L, 3_000L));

        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, OWNER_ID))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("LOT_ALREADY_OPEN");
                    LiveStateResponse state = (LiveStateResponse) api.properties().get("state");
                    assertThat(state.seq()).isEqualTo(1L);
                    assertThat(state.lot().player().id()).isEqualTo(42L);
                    assertThat(state.lot().openingPrice()).isEqualTo(3_000L);
                    assertThat(state.lot().bids()).isEmpty();
                    assertThat(state.lot().version()).isZero();
                    assertThat(state.teams().getFirst().maxBid()).isEqualTo(9_000L);
                });
        verify(playerLots, never()).putUp(any(Long.class));
    }

    @Test
    void liveStateViewersIsZeroWithoutStreamsAndCountsOpenStreamsOfThisAuctionOnly() {
        AuctionRef draft = auction(AuctionStatus.DRAFT);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draft);
        when(teamPurses.pursesOf(AUCTION_ID)).thenReturn(List.of());
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(0, 0, 0, 0));

        // FEAT-026 AC-1
        assertThat(service.getLiveState(PUBLIC_ID).viewers()).isZero();

        LiveSseHub.SseSession first = sseHub.acquireSession(AUCTION_ID);
        sseHub.acquireSession(AUCTION_ID);
        sseHub.acquireSession(AUCTION_ID + 1);
        assertThat(service.getLiveState(PUBLIC_ID).viewers()).isEqualTo(2);

        first.releaseSlot();
        assertThat(service.getLiveState(PUBLIC_ID).viewers()).isEqualTo(1);
    }

    @Test
    void liveAuctionSnapshotReadsTheCurrentViewerCountEachTime() {
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(teamPurses.pursesOf(AUCTION_ID)).thenReturn(List.of());
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(0, 0, 0, 0));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.empty());

        assertThat(service.getLiveState(PUBLIC_ID).viewers()).isZero();

        sseHub.acquireSession(AUCTION_ID);
        sseHub.acquireSession(AUCTION_ID);
        sseHub.acquireSession(AUCTION_ID);
        assertThat(service.getLiveState(PUBLIC_ID).viewers()).isEqualTo(3);
    }

    // ------------------------------------------------------------------ FEAT-024: chosen player

    @Test
    void putsUpTheChosenPlayerAndPublishesLotOpenedLikeARandomPick() {
        stubLiveAuctionWithoutOpenLot();
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(6, 1, 0, 0));
        PlayerLot chosen = player(41L, 2_000L, false);
        when(playerLots.putUp(AUCTION_ID, 41L)).thenReturn(new ChosenPutUp.PutUp(chosen));
        when(playerLots.availableBasePrices(AUCTION_ID)).thenReturn(List.of(1_000L, 1_000L));

        LiveStateResponse opened = service.putUp(PUBLIC_ID, OWNER_ID, 41L);

        assertThat(opened.lot().player().id()).isEqualTo(41L);
        assertThat(opened.lot().openingPrice()).isEqualTo(2_000L);
        assertThat(opened.counts()).isEqualTo(new PlayerStatusCounts(6, 1, 0, 0));
        assertThat(store.get(AUCTION_ID).lot().player().id()).isEqualTo(41L);
        verify(auctionGuard).lockForChange(PUBLIC_ID, OWNER_ID, ChangeScope.LOTS);
        verify(playerLots, never()).putUp(any(Long.class));
        assertThat(meters.get(BiddingMetrics.LOTS).tag("event", "opened").counter().count()).isEqualTo(1);
    }

    @Test
    void answersPlayerNotFoundForAPlayerOutsideTheAuctionWithoutOpeningALot() {
        stubLiveAuctionWithoutOpenLot();
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(7, 0, 0, 0));
        when(playerLots.putUp(AUCTION_ID, 999L)).thenReturn(new ChosenPutUp.NotFound());

        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, OWNER_ID, 999L))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(api.errorCode()).isEqualTo("PLAYER_NOT_FOUND");
                    assertThat(api.properties()).doesNotContainKey("state");
                });
        assertThat(store.get(AUCTION_ID).lot()).isNull();
        verify(playerLots, never()).putUp(any(Long.class));
        verify(playerLots, never()).availableBasePrices(AUCTION_ID);
        assertThat(meters.get(BiddingMetrics.LOTS).tag("event", "opened").counter().count()).isZero();
    }

    @Test
    void answersPlayerNotAvailableWithTheLiveStateForANonAvailablePlayer() {
        stubLiveAuctionWithoutOpenLot();
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(5, 0, 1, 1));
        when(playerLots.putUp(AUCTION_ID, 41L)).thenReturn(new ChosenPutUp.NotAvailable(PlayerStatus.SOLD));

        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, OWNER_ID, 41L))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.errorCode()).isEqualTo("PLAYER_NOT_AVAILABLE");
                    LiveStateResponse state = (LiveStateResponse) api.properties().get("state");
                    assertThat(state.auctionStatus()).isEqualTo(AuctionStatus.LIVE);
                    assertThat(state.lot()).isNull();
                    assertThat(state.counts()).isEqualTo(new PlayerStatusCounts(5, 0, 1, 1));
                });
        assertThat(store.get(AUCTION_ID).lot()).isNull();
        verify(playerLots, never()).putUp(any(Long.class));
    }

    @Test
    void keepsTheExistingChecksBeforeLookingAtTheChosenPlayer() {
        // BR-3: not the owner / not LIVE -> the chosen player is never touched
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, 999L, 41L))
                .isInstanceOfSatisfying(ApiException.class,
                        api -> assertThat(api.errorCode()).isEqualTo("NOT_AUCTION_OWNER"));
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(auction(AuctionStatus.DRAFT));
        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, OWNER_ID, 41L))
                .isInstanceOfSatisfying(ApiException.class,
                        api -> assertThat(api.errorCode()).isEqualTo("AUCTION_NOT_LIVE"));

        // AC-5: a lot is already open -> LOT_ALREADY_OPEN with state, the chosen player stays AVAILABLE
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(teamPurses.pursesOf(AUCTION_ID))
                .thenReturn(List.of(new TeamPurseSummary(1L, "Hawks", null, 201L, 15_000L, 0, 4)));
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(5, 1, 0, 0));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.of(player(42L, null, false)));
        when(playerLots.availableBasePrices(AUCTION_ID)).thenReturn(List.of());
        assertThatThrownBy(() -> service.putUp(PUBLIC_ID, OWNER_ID, 41L))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.errorCode()).isEqualTo("LOT_ALREADY_OPEN");
                    LiveStateResponse state = (LiveStateResponse) api.properties().get("state");
                    assertThat(state.lot().player().id()).isEqualTo(42L);
                });

        verify(playerLots, never()).putUp(any(Long.class), any(Long.class));
        verify(auctionGuard, never()).lockForChange(PUBLIC_ID, OWNER_ID, ChangeScope.LOTS);
    }

    private void stubLiveAuctionWithoutOpenLot() {
        AuctionRef live = auction(AuctionStatus.LIVE);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(auctionGuard.lockForChange(PUBLIC_ID, OWNER_ID, ChangeScope.LOTS)).thenReturn(live);
        when(teamPurses.pursesOf(AUCTION_ID))
                .thenReturn(List.of(new TeamPurseSummary(1L, "Hawks", null, 201L, 15_000L, 0, 4)));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.empty());
    }

    private static AuctionRef auction(AuctionStatus status) {
        return new AuctionRef(AUCTION_ID, PUBLIC_ID, OWNER_ID, status, 1_000L, 15_000L, 4);
    }

    private static PlayerLot player(long id, Long basePrice, boolean hasPhoto) {
        return new PlayerLot(id, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN,
                basePrice, PlayerStatus.IN_BIDDING, hasPhoto, null, null, null, 1L);
    }
}
