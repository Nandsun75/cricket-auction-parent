package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidRules;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerLot;
import com.cricketauction.player.PlayerLots;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit tests for {@link PlayerCardService} (FEAT-020 BR-1 to BR-7). */
@ExtendWith(MockitoExtension.class)
class PlayerCardServiceTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final long AUCTION_ID = 10L;
    private static final Instant OPENED = Instant.parse("2026-12-20T13:45:00Z");

    @Mock
    AuctionDirectory auctionDirectory;

    @Mock
    PlayerLots playerLots;

    @Mock
    TeamDirectory teamDirectory;

    @Mock
    BiddingRepository repository;

    @InjectMocks
    PlayerCardService service;

    @Test
    void soldCardHasOpeningPriceFromSavedLotBidsInSeqOrderAndSoldTeamWithLogo() {
        completed();
        when(playerLots.findById(AUCTION_ID, 41L)).thenReturn(Optional.of(
                player(41L, PlayerStatus.SOLD, null, true, 2_000L, 8L)));
        when(repository.findLot(AUCTION_ID, 41L)).thenReturn(Optional.of(new StoredLot(1_000L, OPENED)));
        when(repository.findBids(AUCTION_ID, 41L)).thenReturn(List.of(
                new StoredBid(1, 7L, 1_000L, OPENED.plusSeconds(20)),
                new StoredBid(2, 8L, 2_000L, OPENED.plusSeconds(41))));
        when(teamDirectory.findAll(AUCTION_ID)).thenReturn(Map.of(
                7L, team(7L, "Hyderabad Hawks", null),
                8L, team(8L, "Mumbai Kings", "/api/v1/auctions/" + PUBLIC_ID + "/teams/8/logo")));

        PlayerCardResponse card = service.card(PUBLIC_ID, "41");

        assertThat(card.playerId()).isEqualTo(41L);
        assertThat(card.firstName()).isEqualTo("Rohit");
        assertThat(card.lastName()).isEqualTo("Sharma");
        assertThat(card.role()).isEqualTo(PlayerRole.BATSMAN);
        assertThat(card.photoUrl()).isEqualTo("/api/v1/auctions/" + PUBLIC_ID + "/players/41/photo");
        assertThat(card.basePrice()).isNull();
        assertThat(card.openingPrice()).isEqualTo(1_000L);
        assertThat(card.result()).isEqualTo("SOLD");
        assertThat(card.soldPrice()).isEqualTo(2_000L);
        assertThat(card.soldTeam()).isEqualTo(new PlayerCardResponse.SoldTeam(
                8L, "Mumbai Kings", "/api/v1/auctions/" + PUBLIC_ID + "/teams/8/logo"));
        assertThat(card.bidCount()).isEqualTo(2);
        assertThat(card.history()).containsExactly(
                new PlayerCardResponse.LotOpened(OPENED, 1_000L),
                new PlayerCardResponse.Bid(1, new PlayerCardResponse.BidTeam(7L, "Hyderabad Hawks"), 1_000L,
                        OPENED.plusSeconds(20)),
                new PlayerCardResponse.Bid(2, new PlayerCardResponse.BidTeam(8L, "Mumbai Kings"), 2_000L,
                        OPENED.plusSeconds(41)));
        assertThat(((PlayerCardResponse.LotOpened) card.history().get(0)).type()).isEqualTo("LOT_OPENED");
        assertThat(((PlayerCardResponse.Bid) card.history().get(1)).type()).isEqualTo("BID");
        verify(auctionDirectory, never()).bidRules(anyLong());
    }

    @Test
    void unsoldCardWithoutBasePriceOpensAtMinBidAndHasEmptyHistory() {
        completed();
        when(playerLots.findById(AUCTION_ID, 42L)).thenReturn(Optional.of(
                player(42L, PlayerStatus.UNSOLD, null, false, null, null)));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(new BidRules(1_000L, 500L, 1, 3, List.of()));

        PlayerCardResponse card = service.card(PUBLIC_ID, "42");

        assertThat(card.result()).isEqualTo("UNSOLD");
        assertThat(card.openingPrice()).isEqualTo(1_000L);
        assertThat(card.basePrice()).isNull();
        assertThat(card.photoUrl()).isNull();
        assertThat(card.soldPrice()).isNull();
        assertThat(card.soldTeam()).isNull();
        assertThat(card.bidCount()).isZero();
        assertThat(card.history()).isEmpty();
        verifyNoInteractions(repository, teamDirectory);
    }

    @Test
    void unsoldCardWithBasePriceOpensAtBasePrice() {
        completed();
        when(playerLots.findById(AUCTION_ID, 43L)).thenReturn(Optional.of(
                player(43L, PlayerStatus.AVAILABLE, 2_500L, false, null, null)));
        when(auctionDirectory.bidRules(AUCTION_ID)).thenReturn(new BidRules(1_000L, 500L, 1, 3, List.of()));

        PlayerCardResponse card = service.card(PUBLIC_ID, "43");

        assertThat(card.result()).isEqualTo("UNSOLD");
        assertThat(card.basePrice()).isEqualTo(2_500L);
        assertThat(card.openingPrice()).isEqualTo(2_500L);
    }

    @Test
    void auctionNotCompletedIsCheckedBeforeThePlayerId() {
        for (AuctionStatus status : List.of(AuctionStatus.DRAFT, AuctionStatus.LIVE)) {
            when(auctionDirectory.find(PUBLIC_ID)).thenReturn(auction(status));
            for (String playerId : List.of("41", "abc", "0")) {
                assertThatThrownBy(() -> service.card(PUBLIC_ID, playerId))
                        .isInstanceOfSatisfying(ApiException.class, e -> {
                            assertThat(e.status().value()).isEqualTo(409);
                            assertThat(e.errorCode()).isEqualTo("AUCTION_NOT_COMPLETED");
                        });
            }
        }
        verifyNoInteractions(playerLots, repository, teamDirectory);
    }

    @Test
    void unknownAuctionPropagatesAuctionNotFound() {
        ApiException notFound = new ApiException(
                org.springframework.http.HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found.");
        when(auctionDirectory.find("Zz9Yy8Xx7Ww6")).thenThrow(notFound);

        assertThatThrownBy(() -> service.card("Zz9Yy8Xx7Ww6", "abc")).isSameAs(notFound);
        verifyNoInteractions(playerLots);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "+1", "01", "1.0", "1e3", " 1", "", "99999999999999999999",
            "1000000000000000000"})
    void playerIdThatIsNotAPositiveWholeNumberIsPlayerNotFound(String raw) {
        completed();

        assertPlayerNotFound(raw);
        verifyNoInteractions(playerLots);
    }

    @Test
    void unknownPlayerOrPlayerOfAnotherAuctionIsPlayerNotFound() {
        completed();
        when(playerLots.findById(AUCTION_ID, 99_999L)).thenReturn(Optional.empty());

        assertPlayerNotFound("99999");
    }

    @Test
    void largestAcceptedPlayerIdIsLookedUp() {
        completed();
        when(playerLots.findById(AUCTION_ID, 999_999_999_999_999_999L)).thenReturn(Optional.empty());

        assertPlayerNotFound("999999999999999999");
        verify(playerLots).findById(AUCTION_ID, 999_999_999_999_999_999L);
    }

    @Test
    void soldPlayerWithoutSavedLotIsAServerError() {
        completed();
        when(playerLots.findById(AUCTION_ID, 41L)).thenReturn(Optional.of(
                player(41L, PlayerStatus.SOLD, null, false, 2_000L, 8L)));
        when(repository.findLot(AUCTION_ID, 41L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.card(PUBLIC_ID, "41"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Missing saved lot");
    }

    @Test
    void soldPlayerWithoutSavedBidsIsAServerError() {
        completed();
        when(playerLots.findById(AUCTION_ID, 41L)).thenReturn(Optional.of(
                player(41L, PlayerStatus.SOLD, null, false, 2_000L, 8L)));
        when(repository.findLot(AUCTION_ID, 41L)).thenReturn(Optional.of(new StoredLot(1_000L, OPENED)));
        when(repository.findBids(AUCTION_ID, 41L)).thenReturn(List.of());

        assertThatThrownBy(() -> service.card(PUBLIC_ID, "41"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Missing saved bids");
    }

    @Test
    void missingTeamIsAServerError() {
        completed();
        when(playerLots.findById(AUCTION_ID, 41L)).thenReturn(Optional.of(
                player(41L, PlayerStatus.SOLD, null, false, 2_000L, 8L)));
        when(repository.findLot(AUCTION_ID, 41L)).thenReturn(Optional.of(new StoredLot(1_000L, OPENED)));
        when(repository.findBids(AUCTION_ID, 41L)).thenReturn(List.of(new StoredBid(1, 8L, 2_000L, OPENED)));
        when(teamDirectory.findAll(AUCTION_ID)).thenReturn(Map.of());

        assertThatThrownBy(() -> service.card(PUBLIC_ID, "41"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Missing team 8");
    }

    private void assertPlayerNotFound(String raw) {
        assertThatThrownBy(() -> service.card(PUBLIC_ID, raw))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(404);
                    assertThat(e.errorCode()).isEqualTo("PLAYER_NOT_FOUND");
                });
    }

    private void completed() {
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(auction(AuctionStatus.COMPLETED));
    }

    private static AuctionRef auction(AuctionStatus status) {
        return new AuctionRef(AUCTION_ID, PUBLIC_ID, 1L, status, 1_000L, 200_000L, 3);
    }

    private static PlayerLot player(
            long id, PlayerStatus status, Long basePrice, boolean hasPhoto, Long soldPrice, Long soldTeamId) {
        return new PlayerLot(id, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, basePrice, status, hasPhoto,
                soldPrice, soldTeamId, soldPrice == null ? null : OPENED.plusSeconds(60), 3L);
    }

    private static TeamSummary team(long id, String name, String logoUrl) {
        return new TeamSummary(id, name, logoUrl, 100L + id, OwnerStatus.ACCEPTED);
    }
}
