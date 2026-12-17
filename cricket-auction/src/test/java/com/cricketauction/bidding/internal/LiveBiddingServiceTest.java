package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import com.cricketauction.team.TeamSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
class LiveBiddingServiceTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final long AUCTION_ID = 10L;
    private static final long AUCTIONEER_ID = 100L;
    private static final long OWNER_1 = 201L;
    private static final long OWNER_2 = 202L;
    private static final long TEAM_1 = 1L;
    private static final long TEAM_2 = 2L;
    private static final Instant NOW = Instant.parse("2026-12-20T13:45:00Z");

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Mock
    AuctionDirectory auctionDirectory;

    @Mock
    AuctionGuard auctionGuard;

    @Mock
    TeamDirectory teamDirectory;

    @Mock
    TeamPurses teamPurses;

    @Mock
    PlayerLots playerLots;

    @Mock
    BiddingRepository biddingRepository;

    LiveAuctionStore store;
    LiveStateLoader stateLoader;
    LiveLotService lotService;
    LiveBiddingService biddingService;

    @BeforeEach
    void setUp() {
        store = new LiveAuctionStore();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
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
        LiveSseHub sseHub = new LiveSseHub(new LiveSseProperties(null, 0, 0));
        BiddingMetrics metrics = new BiddingMetrics(meters, sseHub);
        stateLoader = new LiveStateLoader(auctionDirectory, playerLots, teamPurses, store, sseHub, clock);
        lotService = new LiveLotService(
                auctionDirectory, auctionGuard, playerLots, teamPurses, store, stateLoader, sseHub, tx, metrics);
        biddingService = new LiveBiddingService(
                auctionDirectory,
                auctionGuard,
                teamDirectory,
                teamPurses,
                playerLots,
                biddingRepository,
                store,
                stateLoader,
                sseHub,
                tx,
                metrics);

        lenient().when(auctionDirectory.bidRules(AUCTION_ID))
                .thenReturn(new BidRules(1_000L, 500L, 3, 4, List.of()));
    }

    @Test
    void nonLiveAuctionChecksTeamOwnerAcceptedStatusBeforeAuctionNotLive() {
        AuctionRef draft = auction(AuctionStatus.DRAFT, 15_000L, 1_000L);
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draft);

        when(teamDirectory.findByAuctionAndOwner(AUCTION_ID, 999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> biddingService.placeBid(PUBLIC_ID, 999L, new LotValidator.ValidBid("lot", 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).errorCode()).isEqualTo("NOT_TEAM_OWNER"));

        when(teamDirectory.findByAuctionAndOwner(AUCTION_ID, OWNER_1))
                .thenReturn(Optional.of(new TeamSummary(TEAM_1, "Hawks", null, OWNER_1, OwnerStatus.PENDING)));
        assertThatThrownBy(() -> biddingService.placeBid(PUBLIC_ID, OWNER_1, new LotValidator.ValidBid("lot", 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).errorCode()).isEqualTo("NOT_TEAM_OWNER"));

        when(teamDirectory.findByAuctionAndOwner(AUCTION_ID, OWNER_2))
                .thenReturn(Optional.of(new TeamSummary(TEAM_2, "Kings", null, OWNER_2, OwnerStatus.REJECTED)));
        assertThatThrownBy(() -> biddingService.placeBid(PUBLIC_ID, OWNER_2, new LotValidator.ValidBid("lot", 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).errorCode()).isEqualTo("NOT_TEAM_OWNER"));

        when(teamDirectory.findByAuctionAndOwner(AUCTION_ID, OWNER_1))
                .thenReturn(Optional.of(new TeamSummary(TEAM_1, "Hawks", null, OWNER_1, OwnerStatus.ACCEPTED)));
        assertThatThrownBy(() -> biddingService.placeBid(PUBLIC_ID, OWNER_1, new LotValidator.ValidBid("lot", 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("AUCTION_NOT_LIVE");
                    assertThat(api.properties()).doesNotContainKey("state");
                });
    }

    @Test
    void enforcesBidCheckOrderAndDoubleTapAlreadyLeadingBeforeOutdatedOrClosing() {
        String lotId = openSampleLot(
                new BidRules(1_000L, 500L, 3, 4, List.of()),
                List.of(
                        new TeamPurseSummary(TEAM_1, "Hawks", null, OWNER_1, 15_000L, 0, 4),
                        new TeamPurseSummary(TEAM_2, "Kings", null, OWNER_2, 15_000L, 0, 4)));

        // Non-owner in LIVE auction -> 403 NOT_TEAM_OWNER without DB call to TeamDirectory
        assertThatThrownBy(() -> biddingService.placeBid(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidBid(lotId, 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).errorCode()).isEqualTo("NOT_TEAM_OWNER"));
        verify(teamDirectory, never()).findByAuctionAndOwner(anyLong(), anyLong());

        // Wrong lotId -> 409 NO_OPEN_LOT with state
        assertThatThrownBy(() -> biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid("wrong-lot", 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("NO_OPEN_LOT");
                    assertThat(api.properties()).containsKey("state");
                });

        // Owner 1 places opening bid 1000 -> accepted, version 1
        BidResponse first = biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 0L, 1_000L));
        assertThat(first.accepted()).isTrue();
        assertThat(first.reason()).isNull();
        assertThat(first.lot().version()).isEqualTo(1L);
        assertThat(first.lot().bidOptions()).containsExactly(1_500L, 2_000L, 3_000L);

        // Owner 1 double-taps exact same request (stale version 0, stale amount 1000) -> 200 ALREADY_LEADING
        BidResponse doubleTap = biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 0L, 1_000L));
        assertThat(doubleTap.accepted()).isFalse();
        assertThat(doubleTap.reason()).isEqualTo("ALREADY_LEADING");
        assertThat(doubleTap.lot().version()).isEqualTo(1L);

        // Lot closing -> Owner 1 still sees ALREADY_LEADING, Owner 2 sees LOT_CLOSING
        store.get(AUCTION_ID).lot().markClosing();
        BidResponse leadingDuringClosing = biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 1L, 1_500L));
        assertThat(leadingDuringClosing.accepted()).isFalse();
        assertThat(leadingDuringClosing.reason()).isEqualTo("ALREADY_LEADING");

        assertThatThrownBy(() -> biddingService.placeBid(
                PUBLIC_ID, OWNER_2, new LotValidator.ValidBid(lotId, 1L, 1_500L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("LOT_CLOSING");
                    assertThat(api.properties()).containsKey("state");
                });
        store.get(AUCTION_ID).lot().reopen();

        // Stale version for Owner 2 -> 409 BID_OUTDATED even if amount is invalid (check order BR-5)
        assertThatThrownBy(() -> biddingService.placeBid(
                PUBLIC_ID, OWNER_2, new LotValidator.ValidBid(lotId, 0L, -500L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("BID_OUTDATED");
                    assertThat(api.properties()).containsKey("state");
                });

        // Current version with invalid amounts (0, -500, 1750) -> 400 INVALID_BID_AMOUNT (no state)
        for (long invalidAmount : List.of(0L, -500L, 1_750L)) {
            assertThatThrownBy(() -> biddingService.placeBid(
                    PUBLIC_ID, OWNER_2, new LotValidator.ValidBid(lotId, 1L, invalidAmount)))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(api.errorCode()).isEqualTo("INVALID_BID_AMOUNT");
                        assertThat(api.properties()).doesNotContainKey("state");
                    });
        }

        assertThat(bids("accepted")).isEqualTo(1);
        assertThat(bids("already_leading")).isEqualTo(2);
        assertThat(bids("not_team_owner")).isEqualTo(1);
        assertThat(bids("no_open_lot")).isEqualTo(1);
        assertThat(bids("lot_closing")).isEqualTo(1);
        assertThat(bids("bid_outdated")).isEqualTo(1);
        assertThat(bids("invalid_bid_amount")).isEqualTo(3);
        assertThat(meters.get(BiddingMetrics.LOTS).tag("event", "opened").counter().count()).isEqualTo(1);
    }

    private double bids(String outcome) {
        return meters.get(BiddingMetrics.BIDS).tag("outcome", outcome).counter().count();
    }

    @Test
    void enforcesSquadFullBeforeBidAboveMaxBidAndUpdatesDynamicCanBidWithSlabs() {
        BidRules slabRules = new BidRules(1_000L, 500L, 3, 4, List.of(
                new BidSlab(5_000L, 1_000L),
                new BidSlab(10_000L, 5_000L)));
        // Budget 20,000, pool opening 1,000 -> k=2 -> reserve 2,000 -> maxBid 18,000
        String lotId = openSampleLot(
                slabRules,
                List.of(
                        new TeamPurseSummary(TEAM_1, "Hawks", null, OWNER_1, 20_000L, 0, 4),
                        new TeamPurseSummary(TEAM_2, "Kings", null, OWNER_2, 20_000L, 0, 4)));

        // Progress through slabs per AC-17: 2500 -> 4500 -> 5000 (slab1) -> 9000 -> 10000 (slab2) -> 15000
        biddingService.placeBid(PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 0L, 2_500L));
        biddingService.placeBid(PUBLIC_ID, OWNER_2, new LotValidator.ValidBid(lotId, 1L, 4_500L));
        BidResponse enteredSlab1 = biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 2L, 5_000L));
        assertThat(enteredSlab1.lot().currentRaise()).isEqualTo(1_000L);
        assertThat(enteredSlab1.lot().bidOptions()).containsExactly(6_000L, 7_000L, 9_000L);

        biddingService.placeBid(PUBLIC_ID, OWNER_2, new LotValidator.ValidBid(lotId, 3L, 9_000L));
        BidResponse enteredSlab2 = biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 4L, 10_000L));
        assertThat(enteredSlab2.lot().currentRaise()).isEqualTo(5_000L);
        assertThat(enteredSlab2.lot().bidOptions()).containsExactly(15_000L, 20_000L, 30_000L);
        assertThat(enteredSlab2.teams()).extracting(LiveTeamResponse::canBid).containsExactly(true, true);

        BidResponse pastMax = biddingService.placeBid(
                PUBLIC_ID, OWNER_2, new LotValidator.ValidBid(lotId, 5L, 15_000L));
        assertThat(pastMax.lot().bidOptions()).containsExactly(20_000L, 25_000L, 35_000L);
        assertThat(pastMax.teams()).extracting(LiveTeamResponse::maxBid).containsExactly(18_000L, 18_000L);
        assertThat(pastMax.teams()).extracting(LiveTeamResponse::canBid).containsExactly(false, false);

        assertThatThrownBy(() -> biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 6L, 20_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("BID_ABOVE_MAX_BID");
                    assertThat(api.properties().get("maxBid")).isEqualTo(18_000L);
                    assertThat(api.properties()).containsKey("state");
                });

        // Squad full fires before BID_ABOVE_MAX_BID
        String fullSquadLot = openSampleLot(
                new BidRules(1_000L, 500L, 1, 1, List.of()),
                List.of(
                        new TeamPurseSummary(TEAM_1, "Hawks", null, OWNER_1, 14_000L, 1, 1),
                        new TeamPurseSummary(TEAM_2, "Kings", null, OWNER_2, 15_000L, 0, 1)));
        assertThatThrownBy(() -> biddingService.placeBid(
                PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(fullSquadLot, 0L, 1_000L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("SQUAD_FULL");
                    assertThat(api.properties()).containsKey("state");
                });
    }

    @Test
    void soldChecksOrderPurseFailureAndTxFailureReopenAndSafeRetryAfterNewLot() {
        String lotId = openSampleLot(
                new BidRules(1_000L, 500L, 3, 4, List.of()),
                List.of(
                        new TeamPurseSummary(TEAM_1, "Hawks", null, OWNER_1, 15_000L, 0, 4),
                        new TeamPurseSummary(TEAM_2, "Kings", null, OWNER_2, 15_000L, 0, 4)));

        // Check order: wrong version -> BID_OUTDATED before NO_BIDS
        assertThatThrownBy(() -> biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 1L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).errorCode()).isEqualTo("BID_OUTDATED"));

        // Matching version 0 with 0 bids -> NO_BIDS
        assertThatThrownBy(() -> biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 0L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.errorCode()).isEqualTo("NO_BIDS");
                    assertThat(api.properties()).containsKey("state");
                });

        // Place bid
        biddingService.placeBid(PUBLIC_ID, OWNER_1, new LotValidator.ValidBid(lotId, 0L, 1_000L));

        // PurseCheckFailedException -> reopens lot CLOSING -> OPEN and returns 409 PURSE_CHECK_FAILED with state
        doThrow(new PurseCheckFailedException(TEAM_1)).when(teamPurses).recordPurchase(AUCTION_ID, TEAM_1, 1_000L);
        assertThatThrownBy(() -> biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 1L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.errorCode()).isEqualTo("PURSE_CHECK_FAILED");
                    LiveStateResponse state = (LiveStateResponse) api.properties().get("state");
                    assertThat(state.lot().state()).isEqualTo(LotState.OPEN);
                });
        assertThat(store.get(AUCTION_ID).lot().state()).isEqualTo(LotState.OPEN);

        // Generic DB exception -> reopens lot CLOSING -> OPEN and returns 503 SALE_NOT_SAVED
        org.mockito.Mockito.doReturn(TeamPurse.of(15_000L, 1_000L, 1, 4))
                .when(teamPurses).recordPurchase(AUCTION_ID, TEAM_1, 1_000L);
        doThrow(new DataRetrievalFailureException("db timeout"))
                .when(biddingRepository).insertLot(anyLong(), anyLong(), any(), anyLong(), any(), any());
        assertThatThrownBy(() -> biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 1L)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.errorCode()).isEqualTo("SALE_NOT_SAVED");
                });
        assertThat(store.get(AUCTION_ID).lot().state()).isEqualTo(LotState.OPEN);

        // Fix DB insert -> Sold succeeds, updates in-memory state, and retries work even after a new lot opens
        org.mockito.Mockito.doNothing().when(biddingRepository)
                .insertLot(anyLong(), anyLong(), any(), anyLong(), any(), any());
        when(playerLots.statusCounts(AUCTION_ID)).thenReturn(new PlayerStatusCounts(6, 0, 1, 0));

        SoldResponse sold = biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 1L));
        assertThat(sold.sale().playerId()).isEqualTo(41L);
        assertThat(sold.sale().teamId()).isEqualTo(TEAM_1);
        assertThat(sold.sale().price()).isEqualTo(1_000L);
        assertThat(sold.sale().bidCount()).isEqualTo(1);
        assertThat(sold.purse().remaining()).isEqualTo(14_000L);
        assertThat(store.get(AUCTION_ID).lot()).isNull();

        // Open a second lot in memory, then retry Sold for the first lotId -> still 200 safe retry!
        AuctionLiveState live = store.get(AUCTION_ID);
        live.openLot(stateLoader.buildInMemoryLot(
                live.bidRules(),
                player(42L),
                List.of(1_000L, 1_000L, 1_000L),
                List.of(new TeamPurseSummary(TEAM_1, "Hawks", null, OWNER_1, 14_000L, 1, 4))));
        SoldResponse retryAfterNextLot = biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 1L));
        assertThat(retryAfterNextLot).isEqualTo(sold);
        verify(playerLots, org.mockito.Mockito.times(3)).recordSale(anyLong(), anyLong(), anyLong(), anyLong(), any());

        // After memory clear (restart), DB fallback resolves safe retry even with another lot open
        store.clearForTest();
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.of(player(42L)));
        when(playerLots.availableBasePrices(AUCTION_ID)).thenReturn(List.of(1_000L, 1_000L));
        when(teamPurses.pursesOf(AUCTION_ID)).thenReturn(List.of(
                new TeamPurseSummary(TEAM_1, "Hawks", null, OWNER_1, 14_000L, 1, 4),
                new TeamPurseSummary(TEAM_2, "Kings", null, OWNER_2, 15_000L, 0, 4)));
        when(biddingRepository.findSaleByLotId(AUCTION_ID, lotId)).thenReturn(Optional.of(sold.sale()));

        SoldResponse retryAfterRestart = biddingService.markSold(
                PUBLIC_ID, AUCTIONEER_ID, new LotValidator.ValidSold(lotId, 1L));
        assertThat(retryAfterRestart).isEqualTo(sold);

        // Only the one real sale is counted, never the failed attempts or the safe retries
        assertThat(meters.get(BiddingMetrics.LOTS).tag("event", "sold").counter().count()).isEqualTo(1);
        assertThat(meters.get(BiddingMetrics.SOLD_PRICE).summary().totalAmount()).isEqualTo(1_000);
        assertThat(meters.get(BiddingMetrics.SOLD_BIDS).summary().totalAmount()).isEqualTo(1);
    }

    private String openSampleLot(BidRules rules, List<TeamPurseSummary> teams) {
        store.clearForTest();
        AuctionRef live = auction(AuctionStatus.LIVE, 15_000L, rules.minBid());
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(live);
        when(auctionDirectory.findById(AUCTION_ID)).thenReturn(live);
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(rules);
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.LOTS)).thenReturn(live);
        when(teamPurses.pursesOf(AUCTION_ID)).thenReturn(teams);
        when(playerLots.statusCounts(AUCTION_ID))
                .thenReturn(new PlayerStatusCounts(7, 0, 0, 0))
                .thenReturn(new PlayerStatusCounts(6, 1, 0, 0));
        when(playerLots.findInBidding(AUCTION_ID)).thenReturn(Optional.empty());
        when(playerLots.putUp(AUCTION_ID)).thenReturn(Optional.of(player(41L)));
        when(playerLots.availableBasePrices(AUCTION_ID))
                .thenReturn(Arrays.asList(null, null, null, null, null, null));

        return lotService.putUp(PUBLIC_ID, AUCTIONEER_ID).lot().lotId();
    }

    private static AuctionRef auction(AuctionStatus status, long budget, long minBid) {
        return new AuctionRef(AUCTION_ID, PUBLIC_ID, AUCTIONEER_ID, status, minBid, budget, 4);
    }

    private static PlayerLot player(long id) {
        return new PlayerLot(id, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN,
                null, PlayerStatus.IN_BIDDING, false, null, null, null, 1L);
    }
}
