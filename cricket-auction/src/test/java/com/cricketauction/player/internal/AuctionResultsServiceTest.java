package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class AuctionResultsServiceTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

    @Mock
    PlayerRepository repository;
    @Mock
    AuctionDirectory auctionDirectory;
    @Mock
    TeamDirectory teamDirectory;

    @Test
    void rejectsUnknownOrNonCompletedAuction() {
        AuctionResultsService service = service();

        when(auctionDirectory.find(PUBLIC_ID))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found."));
        assertThatThrownBy(() -> service.mvp(PUBLIC_ID, new PlayerValidator.PageQuery(0, 20)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo("AUCTION_NOT_FOUND");

        for (AuctionStatus nonCompleted : new AuctionStatus[]{AuctionStatus.DRAFT, AuctionStatus.LIVE}) {
            org.mockito.Mockito.doReturn(auction(nonCompleted)).when(auctionDirectory).find(PUBLIC_ID);
            assertThatThrownBy(() -> service.mvp(PUBLIC_ID, new PlayerValidator.PageQuery(0, 20)))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(api.errorCode()).isEqualTo("AUCTION_NOT_COMPLETED");
                        assertThat(api.getMessage())
                                .isEqualTo("Results are available after the auction is completed.");
                    });
            assertThatThrownBy(() -> service.players(PUBLIC_ID, new PlayerValidator.PageQuery(0, 20)))
                    .isInstanceOf(ApiException.class)
                    .extracting("errorCode").isEqualTo("AUCTION_NOT_COMPLETED");
        }

        verifyNoInteractions(repository, teamDirectory);
    }

    @Test
    void mvpReturnsEmptyAndSkipsTeamLookupWhenNoSoldPlayersOrPagePastEnd() {
        AuctionResultsService service = service();
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(auction(AuctionStatus.COMPLETED));
        when(repository.countSoldByAuction(1L)).thenReturn(0L);

        ResultsPageResponse<MvpResultItem> empty = service.mvp(PUBLIC_ID, new PlayerValidator.PageQuery(0, 20));
        assertThat(empty.items()).isEmpty();
        assertThat(empty.totalElements()).isZero();
        assertThat(empty.page()).isZero();
        assertThat(empty.size()).isEqualTo(20);

        when(repository.countSoldByAuction(1L)).thenReturn(3L);
        ResultsPageResponse<MvpResultItem> pastEnd = service.mvp(PUBLIC_ID, new PlayerValidator.PageQuery(2, 2));
        assertThat(pastEnd.items()).isEmpty();
        assertThat(pastEnd.totalElements()).isEqualTo(3L);
        assertThat(pastEnd.page()).isEqualTo(2);
        assertThat(pastEnd.size()).isEqualTo(2);

        verify(repository, never()).findMvpPage(anyLong(), anyInt(), anyLong());
        verifyNoInteractions(teamDirectory);
    }

    @Test
    void mvpComputesCrossPageRanksAndMapsSoldTeamAndPhotoUrl() {
        AuctionResultsService service = service();
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(auction(AuctionStatus.COMPLETED));
        when(repository.countSoldByAuction(1L)).thenReturn(5L);
        PlayerRow p3 = soldRow(13L, "Virat", null, PlayerRole.BATSMAN, "players/1/13/p.jpg", 30_000L, 7L);
        PlayerRow p4 = soldRow(14L, "Jasprit", "Bumrah", PlayerRole.BOWLER, null, 20_000L, 8L);
        when(repository.findMvpPage(1L, 2, 2L)).thenReturn(List.of(p3, p4));
        when(teamDirectory.findAll(1L)).thenReturn(Map.of(
                7L, new TeamSummary(7L, "Hyderabad Hawks", "/api/v1/auctions/" + PUBLIC_ID + "/teams/7/logo",
                        101L, OwnerStatus.ACCEPTED),
                8L, new TeamSummary(8L, "Mumbai Kings", null, 102L, OwnerStatus.ACCEPTED)));

        ResultsPageResponse<MvpResultItem> page1 = service.mvp(PUBLIC_ID, new PlayerValidator.PageQuery(1, 2));

        assertThat(page1.page()).isEqualTo(1);
        assertThat(page1.size()).isEqualTo(2);
        assertThat(page1.totalElements()).isEqualTo(5L);
        assertThat(page1.items()).containsExactly(
                new MvpResultItem(3L, 13L, "Virat", null, PlayerRole.BATSMAN,
                        "/api/v1/auctions/" + PUBLIC_ID + "/players/13/photo", 30_000L,
                        new SoldTeamItem(7L, "Hyderabad Hawks",
                                "/api/v1/auctions/" + PUBLIC_ID + "/teams/7/logo")),
                new MvpResultItem(4L, 14L, "Jasprit", "Bumrah", PlayerRole.BOWLER,
                        null, 20_000L,
                        new SoldTeamItem(8L, "Mumbai Kings", null)));
    }

    @Test
    void playersSkipsTeamLookupWhenAllUnsoldAndMapsMixedSoldAndUnsold() {
        AuctionResultsService service = service();
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(auction(AuctionStatus.COMPLETED));
        when(repository.countByAuction(1L)).thenReturn(2);

        PlayerRow u1 = unsoldRow(11L, "Rohit", "Sharma", null);
        PlayerRow u2 = unsoldRow(12L, "Sachin", null, "players/1/12/a.png");
        when(repository.findPlayersPage(1L, 20, 0L)).thenReturn(List.of(u1, u2));

        ResultsPageResponse<PlayerResultItem> allUnsold =
                service.players(PUBLIC_ID, new PlayerValidator.PageQuery(0, 20));
        assertThat(allUnsold.items()).containsExactly(
                new PlayerResultItem(11L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, "UNSOLD", null, null),
                new PlayerResultItem(12L, "Sachin", null, PlayerRole.BATSMAN,
                        "/api/v1/auctions/" + PUBLIC_ID + "/players/12/photo", "UNSOLD", null, null));
        verifyNoInteractions(teamDirectory);

        PlayerRow s1 = soldRow(11L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, 50_000L, 7L);
        when(repository.findPlayersPage(1L, 20, 0L)).thenReturn(List.of(s1, u2));
        when(teamDirectory.findAll(1L)).thenReturn(Map.of(
                7L, new TeamSummary(7L, "Hyderabad Hawks", null, 101L, OwnerStatus.ACCEPTED)));

        ResultsPageResponse<PlayerResultItem> mixed =
                service.players(PUBLIC_ID, new PlayerValidator.PageQuery(0, 20));
        assertThat(mixed.items()).containsExactly(
                new PlayerResultItem(11L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, "SOLD", 50_000L,
                        new SoldTeamItem(7L, "Hyderabad Hawks", null)),
                new PlayerResultItem(12L, "Sachin", null, PlayerRole.BATSMAN,
                        "/api/v1/auctions/" + PUBLIC_ID + "/players/12/photo", "UNSOLD", null, null));
    }

    private AuctionResultsService service() {
        return new AuctionResultsService(repository, auctionDirectory, teamDirectory);
    }

    private static AuctionRef auction(AuctionStatus status) {
        return new AuctionRef(1L, PUBLIC_ID, 42L, status, 1_000L, 200_000L, 15);
    }

    private static PlayerRow soldRow(
            long id, String first, String last, PlayerRole role, String photoKey, long price, long teamId) {
        return new PlayerRow(id, 1L, first, last, role, "9876543210", 2_000L, PlayerStatus.SOLD,
                photoKey, photoKey == null ? null : "image/jpeg", price, teamId, NOW, 2L, NOW, NOW);
    }

    private static PlayerRow unsoldRow(long id, String first, String last, String photoKey) {
        return new PlayerRow(id, 1L, first, last, PlayerRole.BATSMAN, "9876543211", 2_000L, PlayerStatus.UNSOLD,
                photoKey, photoKey == null ? null : "image/png", null, null, null, 1L, NOW, NOW);
    }
}
