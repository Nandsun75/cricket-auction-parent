package com.cricketauction.functional;

import static com.cricketauction.functional.FEAT015AuctionResultsFT.getPlayersResult;
import static com.cricketauction.functional.PlayerCardTestHelper.BID_KEYS;
import static com.cricketauction.functional.PlayerCardTestHelper.CARD_KEYS;
import static com.cricketauction.functional.PlayerCardTestHelper.HISTORY_TEAM_KEYS;
import static com.cricketauction.functional.PlayerCardTestHelper.LOT_OPENED_KEYS;
import static com.cricketauction.functional.PlayerCardTestHelper.MIN_BID;
import static com.cricketauction.functional.PlayerCardTestHelper.SOLD_TEAM_KEYS;
import static com.cricketauction.functional.PlayerCardTestHelper.assertSameInstant;
import static com.cricketauction.functional.PlayerCardTestHelper.cardOf;
import static com.cricketauction.functional.PlayerCardTestHelper.completedCardScenario;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
import static com.cricketauction.functional.PlayerCardTestHelper.historyOf;
import static com.cricketauction.functional.PlayerCardTestHelper.instantOf;
import static com.cricketauction.functional.PlayerCardTestHelper.mapOf;
import static com.cricketauction.functional.PlayerCardTestHelper.num;
import static com.cricketauction.functional.PlayerTestHelper.photoPath;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.TeamLogoTestHelper.logoPath;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.PlayerCardTestHelper.CardScenario;
import com.cricketauction.functional.PlayerCardTestHelper.SoldLot;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-020 (Player card with bid history), the card's content on a COMPLETED auction: AC-1 sold player with two bids,
 * AC-2 unsold player, AC-3 sold after an earlier unsold lot (only the sold lot's history), AC-4 base price sold at the
 * opening bid, AC-7 no phone, AC-8 same body for anonymous and A, and BR-3/BR-4/BR-5/BR-6 field rules. One read-only
 * scenario (built once per class) serves every test here.
 */
@Tag("FEAT-020")
class FEAT020PlayerCardFT extends FunctionalTestBase {

    private static CardScenario scenario;

    private static synchronized CardScenario s() {
        if (scenario == null) {
            scenario = completedCardScenario();
        }
        return scenario;
    }

    private static Map<String, Object> anonCard(long playerId) {
        return cardOf(getCard(null, s().id(), playerId));
    }

    private static void assertSoldTeam(Object soldTeam, long id, String name, String logoUrl) {
        Map<String, Object> team = mapOf(soldTeam);
        assertThat(team).containsKeys(SOLD_TEAM_KEYS.toArray(String[]::new));
        assertThat(num(team.get("id"))).isEqualTo(id);
        assertThat(team.get("name")).isEqualTo(name);
        assertThat(team.get("logoUrl")).isEqualTo(logoUrl);
    }

    private static void assertLotOpened(Map<String, Object> entry, long amount, Instant openedAt) {
        assertThat(entry.get("type")).isEqualTo("LOT_OPENED");
        assertThat(num(entry.get("amount"))).isEqualTo(amount);
        assertSameInstant(entry.get("at"), openedAt);
    }

    private static void assertBid(
            Map<String, Object> entry, int seq, long teamId, String teamName, long amount, Map<String, Object> liveBid) {
        assertThat(entry.get("type")).isEqualTo("BID");
        assertThat(num(entry.get("seq"))).isEqualTo(seq);
        Map<String, Object> team = mapOf(entry.get("team"));
        assertThat(num(team.get("id"))).isEqualTo(teamId);
        assertThat(team.get("name")).isEqualTo(teamName);
        assertThat(num(entry.get("amount"))).isEqualTo(amount);
        assertSameInstant(entry.get("at"), Instant.parse((String) liveBid.get("at")));
    }

    /** BR-4 / AC-1: times never go backwards and none is after the sale. */
    private static void assertTimesAscending(List<Map<String, Object>> history, Map<String, Object> sale) {
        List<Instant> times = new ArrayList<>();
        for (Map<String, Object> entry : history) {
            times.add(instantOf(entry.get("at")));
        }
        for (int i = 1; i < times.size(); i++) {
            assertThat(times.get(i)).as("history[%d].at", i).isAfterOrEqualTo(times.get(i - 1));
        }
        assertThat(times.get(times.size() - 1)).isBeforeOrEqualTo(Instant.parse((String) sale.get("soldAt")));
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    @Tag("AC-4")
    @Tag("BR-3")
    @Tag("BR-4")
    @Tag("BR-5")
    void soldPlayerCardShowsOpeningPriceBothBidsInSeqOrderFinalPriceAndBuyerWithLogo() {
        CardScenario s = s();
        SoldLot lot = s.pLot();
        Map<String, Object> card = anonCard(s.p());

        assertThat(card).containsKeys(CARD_KEYS.toArray(String[]::new));
        assertThat(num(card.get("playerId"))).isEqualTo(s.p());
        assertThat((String) card.get("firstName")).startsWith("Rohit");
        assertThat(card.get("lastName")).isEqualTo("Sharma");
        assertThat(card.get("role")).isEqualTo("BATSMAN");
        assertThat(card.get("basePrice")).isNull();
        assertThat(num(card.get("openingPrice"))).isEqualTo(1_000L);
        assertThat(card.get("result")).isEqualTo("SOLD");
        assertThat(num(card.get("soldPrice"))).isEqualTo(2_000L);
        assertThat(num(card.get("bidCount"))).isEqualTo(2L);
        assertSoldTeam(card.get("soldTeam"), s.t2(), s.t2Name(), logoPath(s.id(), s.t2()));

        List<Map<String, Object>> history = historyOf(card);
        assertThat(history).hasSize(3);
        assertLotOpened(history.get(0), 1_000L, lot.openedAt());
        assertBid(history.get(1), 1, s.t1(), s.t1Name(), 1_000L, lot.bids().get(0));
        assertBid(history.get(2), 2, s.t2(), s.t2Name(), 2_000L, lot.bids().get(1));
        assertTimesAscending(history, lot.sale());
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-3")
    void soldCardAgreesWithTheSaleAndFeat015ResultsAndItsPhotoAndLogoUrlsServeTheUploadedImages() {
        CardScenario s = s();
        Map<String, Object> card = anonCard(s.p());
        Map<String, Object> sale = s.pLot().sale();

        assertThat(num(card.get("soldPrice"))).isEqualTo(num(sale.get("price")));
        assertThat(num(mapOf(card.get("soldTeam")).get("id"))).isEqualTo(num(sale.get("teamId")));
        assertThat(num(card.get("bidCount"))).isEqualTo(num(sale.get("bidCount")));

        // photoUrl as in FEAT-015 and it serves the uploaded photo
        assertThat(card.get("photoUrl")).isEqualTo(photoPath(s.id(), s.p()));
        Response photo = given().get((String) card.get("photoUrl"));
        photo.then().statusCode(200);
        assertThat(photo.asByteArray()).isEqualTo(s.pPhoto());

        // soldTeam.logoUrl serves T2's logo
        Response logo = given().get((String) mapOf(card.get("soldTeam")).get("logoUrl"));
        logo.then().statusCode(200);
        assertThat(logo.asByteArray()).isEqualTo(s.t2Logo());

        // every card matches its row in GET .../results/players (FEAT-015)
        List<Map<String, Object>> rows = getPlayersResult(null, s.id()).then().statusCode(200).extract().path("items");
        assertThat(rows).hasSize(6);
        for (Map<String, Object> row : rows) {
            Map<String, Object> c = anonCard(num(row.get("playerId")));
            for (String key : List.of("playerId", "firstName", "lastName", "role", "photoUrl", "result", "soldPrice", "soldTeam")) {
                assertThat(c.get(key)).as("%s of player %s", key, row.get("playerId")).isEqualTo(row.get(key));
            }
        }
    }

    // ------------------------------------------------------------------ AC-2 & BR-5

    @Test
    @Tag("AC-2")
    @Tag("AC-4")
    @Tag("BR-5")
    void unsoldPlayerCardHasEmptyHistoryZeroBidsNoPriceNoTeamAndMinBidAsOpeningPrice() {
        CardScenario s = s();
        Map<String, Object> card = anonCard(s.q());

        assertThat(card).containsKeys(CARD_KEYS.toArray(String[]::new));
        assertThat(num(card.get("playerId"))).isEqualTo(s.q());
        assertThat(card.get("lastName")).isNull();
        assertThat(card.get("role")).isEqualTo("ALL_ROUNDER");
        assertThat(card.get("photoUrl")).isNull();
        assertThat(card.get("result")).isEqualTo("UNSOLD");
        assertThat(historyOf(card)).isEmpty();
        assertThat(num(card.get("bidCount"))).isZero();
        assertThat(card).containsEntry("soldPrice", null).containsEntry("soldTeam", null);
        assertThat(card.get("basePrice")).isNull();
        assertThat(num(card.get("openingPrice"))).isEqualTo(MIN_BID);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-5")
    void unsoldPlayerWithBasePriceShowsItAsBasePriceAndOpeningPrice() {
        CardScenario s = s();
        Map<String, Object> card = anonCard(s.x());

        assertThat(card.get("result")).isEqualTo("UNSOLD");
        assertThat(num(card.get("basePrice"))).isEqualTo(3_000L);
        assertThat(num(card.get("openingPrice"))).isEqualTo(3_000L);
        assertThat(historyOf(card)).isEmpty();
        assertThat(num(card.get("bidCount"))).isZero();
        assertThat(card).containsEntry("soldPrice", null).containsEntry("soldTeam", null);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    @Tag("BR-5")
    void everyUnsoldPlayerHasEmptyHistoryWhetherMarkedUnsoldInBiddingOrNeverPutUp() {
        CardScenario s = s();
        for (long id : List.of(s.q(), s.x(), s.y())) {
            Map<String, Object> card = anonCard(id);
            assertThat(card.get("result")).as("player %d (marked unsold in bidding: %s)", id,
                            s.markedUnsoldInBidding().contains(id))
                    .isEqualTo("UNSOLD");
            assertThat(historyOf(card)).isEmpty();
            assertThat(num(card.get("bidCount"))).isZero();
            assertThat(card).containsEntry("soldPrice", null).containsEntry("soldTeam", null);
        }
    }

    // ------------------------------------------------------------------ AC-3

    @Test
    @Tag("AC-3")
    @Tag("BR-4")
    void playerSoldAfterAnEarlierUnsoldLotShowsOnlyTheSoldLot() {
        CardScenario s = s();
        SoldLot lot = s.rLot();
        Map<String, Object> card = anonCard(s.r());

        assertThat(card.get("result")).isEqualTo("SOLD");
        assertThat(num(card.get("soldPrice"))).isEqualTo(1_000L);
        assertThat(num(card.get("bidCount"))).isEqualTo(1L);
        assertSoldTeam(card.get("soldTeam"), s.t2(), s.t2Name(), logoPath(s.id(), s.t2()));

        List<Map<String, Object>> history = historyOf(card);
        assertThat(history).hasSize(2);
        assertLotOpened(history.get(0), 1_000L, lot.openedAt());
        assertThat(instantOf(history.get(0).get("at"))).isAfter(s.rFirstOpenedAt());
        assertBid(history.get(1), 1, s.t2(), s.t2Name(), 1_000L, lot.bids().get(0));
        assertTimesAscending(history, lot.sale());
    }

    // ------------------------------------------------------------------ AC-4

    @Test
    @Tag("AC-4")
    @Tag("BR-3")
    @Tag("BR-4")
    void basePricePlayerSoldAtItsOpeningBidShowsBaseAndOpeningPriceAndOneBid() {
        CardScenario s = s();
        SoldLot lot = s.baseLot();
        Map<String, Object> card = anonCard(s.base());

        assertThat(num(card.get("basePrice"))).isEqualTo(2_000L);
        assertThat(num(card.get("openingPrice"))).isEqualTo(2_000L);
        assertThat(card.get("result")).isEqualTo("SOLD");
        assertThat(num(card.get("soldPrice"))).isEqualTo(2_000L);
        assertThat(num(card.get("bidCount"))).isEqualTo(1L);
        // T1 has no logo
        assertSoldTeam(card.get("soldTeam"), s.t1(), s.t1Name(), null);

        List<Map<String, Object>> history = historyOf(card);
        assertThat(history).hasSize(2);
        assertLotOpened(history.get(0), 2_000L, lot.openedAt());
        assertBid(history.get(1), 1, s.t1(), s.t1Name(), 2_000L, lot.bids().get(0));
        assertTimesAscending(history, lot.sale());
    }

    // ------------------------------------------------------------------ AC-7 & BR-6

    @Test
    @Tag("AC-7")
    @Tag("BR-6")
    void cardOfAPlayerWithAPhoneHasNoPhoneForAnonymousAuctioneerOrOwner() {
        CardScenario s = s();
        for (String token : new String[] {null, s.token(), s.o1().accessToken(), s.o2().accessToken()}) {
            Response response = getCard(token, s.id(), s.p());
            Map<String, Object> card = cardOf(response);
            assertThat(card).doesNotContainKey("phone");
            assertThat(response.asString()).doesNotContain(s.pPhone());
            for (Map<String, Object> entry : historyOf(card)) {
                assertThat(entry).doesNotContainKey("phone");
                if (entry.get("team") != null) {
                    assertThat(mapOf(entry.get("team"))).doesNotContainKey("phone");
                }
            }
            assertThat(response.asString())
                    .doesNotContain(s.o1().phone())
                    .doesNotContain(s.o2().phone())
                    .doesNotContain(s.f().a().phone());
        }
    }

    // ------------------------------------------------------------------ AC-8 & BR-1

    @Test
    @Tag("AC-8")
    @Tag("BR-1")
    void sameCardForAnonymousAuctioneerOwnersAndAnUnrelatedUser() {
        CardScenario s = s();
        TestUser b = registerUserAccount("Bala", "Viewer");
        TestUser otherAuctioneer = freshAuctioneer();
        for (long id : List.of(s.p(), s.base(), s.r(), s.q(), s.x(), s.y())) {
            Map<String, Object> anon = anonCard(id);
            for (String token : new String[] {
                s.token(), s.o1().accessToken(), s.o2().accessToken(), b.accessToken(), otherAuctioneer.accessToken()
            }) {
                assertThat(cardOf(getCard(token, s.id(), id))).as("card of %d", id).isEqualTo(anon);
            }
        }
    }

    // ------------------------------------------------------------------ AC-1, BR-3 / BR-4 exact keys (BA answer 2026-12-16)

    @Test
    @Tag("BR-3")
    @Tag("BR-4")
    @Tag("AC-1")
    void cardSoldTeamAndHistoryEntriesCarryExactlyTheListedKeys() {
        CardScenario s = s();
        for (long id : List.of(s.p(), s.base(), s.r(), s.q(), s.x())) {
            Map<String, Object> card = anonCard(id);
            assertThat(card).as("card of %d", id).containsOnlyKeys(CARD_KEYS);
            if (card.get("soldTeam") != null) {
                assertThat(mapOf(card.get("soldTeam"))).containsOnlyKeys(SOLD_TEAM_KEYS);
            }
            for (Map<String, Object> entry : historyOf(card)) {
                if ("LOT_OPENED".equals(entry.get("type"))) {
                    assertThat(entry).containsOnlyKeys(LOT_OPENED_KEYS);
                } else {
                    assertThat(entry).containsOnlyKeys(BID_KEYS);
                    assertThat(mapOf(entry.get("team"))).containsOnlyKeys(HISTORY_TEAM_KEYS);
                }
            }
        }
    }
}
