package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.listPlayersByStatus;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.LiveBiddingTestHelper.saleOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.getLiveState;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Bug fix: a team's squad read while the auction is LIVE ({@code GET .../players?soldTeamId=}) showed only base
 * prices, because the player response left out what the player was sold for until the auction was COMPLETED.
 * A SOLD player now carries {@code soldPrice}, {@code soldTeamId} and {@code soldAt}; any other player leaves
 * those keys out (so FEAT-004's shape for AVAILABLE players is unchanged).
 */
@Tag("FEAT-004")
@Tag("BUG-squad-sold-price")
class FEAT004SquadSoldPriceFT extends FunctionalTestBase {

    private record Sale(long playerId, long price, Instant soldAt) {}

    /** Opens a lot, lets the given owners bid the given amounts in turn, and sells it to the last bidder. */
    private static Sale sellNextLot(LiveFixture f, int[] owners, long[] amounts) {
        Map<String, Object> opened = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        String lotId = lotIdOf(opened);
        long playerId = lotPlayerIdOf(opened);
        for (int i = 0; i < owners.length; i++) {
            bid(f.owner(owners[i]).accessToken(), f.id(), lotId, i, amounts[i]).then().statusCode(200);
        }
        Response res = sold(f.token(), f.id(), lotId, owners.length);
        res.then().statusCode(200);
        Map<String, Object> sale = saleOf(res);
        return new Sale(playerId, ((Number) sale.get("price")).longValue(), Instant.parse((String) sale.get("soldAt")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void liveSquadShowsWhatEachPlayerWasSoldForToViewersAndTheAuctioneer() {
        LiveFixture f = standardLiveFixture();
        long t2 = f.team(1);

        // Two players go to T2 at different prices: 2,000 after a bidding war, 1,000 on a single bid.
        Sale first = sellNextLot(f, new int[] {0, 1}, new long[] {1_000L, 2_000L});
        Sale second = sellNextLot(f, new int[] {1}, new long[] {1_000L});

        // The auction is still LIVE.
        assertThat(stateMap(getLiveState(null, f.id()).then().statusCode(200).extract().response())
                .get("auctionStatus")).isEqualTo("LIVE");

        // Anonymous viewer and auctioneer both see the sold price in T2's squad.
        for (String token : new String[] {null, f.token()}) {
            List<Map<String, Object>> squad =
                    listPlayersBySoldTeamId(token, f.id(), t2).then().statusCode(200).extract().path("$");
            assertThat(squad).hasSize(2);
            for (Sale sale : List.of(first, second)) {
                Map<String, Object> player = squad.stream()
                        .filter(p -> ((Number) p.get("id")).longValue() == sale.playerId())
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("player " + sale.playerId() + " missing from squad"));
                assertThat(player.get("status")).isEqualTo("SOLD");
                assertThat(((Number) player.get("soldPrice")).longValue()).isEqualTo(sale.price());
                assertThat(((Number) player.get("soldTeamId")).longValue()).isEqualTo(t2);
                assertThat(Instant.parse((String) player.get("soldAt"))).isEqualTo(sale.soldAt());
                // the sold price is not the base price the squad used to show
                assertThat(player.get("basePrice")).isNull();
            }
        }
        assertThat(first.price()).isEqualTo(2_000L);
        assertThat(second.price()).isEqualTo(1_000L);

        // The single-player read agrees with the squad.
        Map<String, Object> one = getPlayer(f.id(), first.playerId()).then().statusCode(200).extract().path("$");
        assertThat(((Number) one.get("soldPrice")).longValue()).isEqualTo(2_000L);
        assertThat(((Number) one.get("soldTeamId")).longValue()).isEqualTo(t2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void playersThatAreNotSoldLeaveTheSoldKeysOut() {
        LiveFixture f = standardLiveFixture();

        // One player goes UNSOLD; the rest stay AVAILABLE.
        Map<String, Object> opened = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
        long unsoldId = lotPlayerIdOf(opened);
        unsold(f.token(), f.id(), lotIdOf(opened), 0L).then().statusCode(200);

        List<Map<String, Object>> notSold = listPlayersByStatus(f.token(), f.id(), "AVAILABLE", "UNSOLD")
                .then().statusCode(200).extract().path("$");
        assertThat(notSold).hasSize(f.playerIds().size());
        assertThat(notSold).anySatisfy(p -> {
            assertThat(((Number) p.get("id")).longValue()).isEqualTo(unsoldId);
            assertThat(p.get("status")).isEqualTo("UNSOLD");
        });
        for (Map<String, Object> player : notSold) {
            assertThat(player).doesNotContainKeys("soldPrice", "soldTeamId", "soldAt");
        }
        assertThat((Map<String, Object>) getPlayer(f.id(), unsoldId).then().statusCode(200).extract().path("$"))
                .doesNotContainKeys("soldPrice", "soldTeamId", "soldAt");
    }
}
