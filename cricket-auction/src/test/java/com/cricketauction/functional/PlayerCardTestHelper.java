package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.FEAT019MakePlayerAvailableFT.makeAvailable;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.bidsOf;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.customDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validPng;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared HTTP-only helpers and the sold/unsold scenario for FEAT-020 (Player card with bid history). Owned by the
 * functional-tester agent; written from the story's rules and ACs only, never imports application classes.
 */
final class PlayerCardTestHelper {

    static final long BUDGET = 15_000L;
    static final long MIN_BID = 1_000L;
    static final long INCREMENT = 500L;
    static final int MIN_PLAYERS = 1;
    static final int MAX_PLAYERS = 3;

    /** BR-3: the card's keys. */
    static final List<String> CARD_KEYS = List.of(
            "playerId",
            "firstName",
            "lastName",
            "role",
            "photoUrl",
            "basePrice",
            "openingPrice",
            "result",
            "soldPrice",
            "soldTeam",
            "bidCount",
            "history");

    static final List<String> SOLD_TEAM_KEYS = List.of("id", "name", "logoUrl");
    /** BR-4: LOT_OPENED entry keys and BID entry keys (exact set pending the BA, see the story discussion). */
    static final List<String> LOT_OPENED_KEYS = List.of("type", "at", "amount");
    static final List<String> BID_KEYS = List.of("type", "seq", "team", "amount", "at");
    static final List<String> HISTORY_TEAM_KEYS = List.of("id", "name");

    private PlayerCardTestHelper() {}

    // ------------------------------------------------------------------ HTTP

    static String cardPath(String auctionId, Object playerId) {
        return AUCTIONS + "/" + auctionId + "/results/players/" + playerId;
    }

    /** GET the card; {@code null} token = anonymous. */
    static Response getCard(String token, String auctionId, Object playerId) {
        return authed(token).get(cardPath(auctionId, playerId));
    }

    static Map<String, Object> cardOf(Response response) {
        response.then().statusCode(200);
        assertThat(response.contentType()).startsWith("application/json");
        return response.path("$");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> historyOf(Map<String, Object> card) {
        return (List<Map<String, Object>>) card.get("history");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mapOf(Object value) {
        return (Map<String, Object>) value;
    }

    static long num(Object value) {
        return ((Number) value).longValue();
    }

    static Instant instantOf(Object value) {
        assertThat(value).isInstanceOf(String.class);
        String text = (String) value;
        assertThat(text).as("UTC time").endsWith("Z");
        return Instant.parse(text);
    }

    /** Same instant within 1 ms (the server may keep finer precision in memory than in storage). */
    static void assertSameInstant(Object actual, Instant expected) {
        Instant got = instantOf(actual);
        assertThat(Duration.between(expected, got).abs()).isLessThanOrEqualTo(Duration.ofMillis(1));
    }

    // ------------------------------------------------------------------ scenario

    /** One lot that ended in a sale: what the live API showed while it happened. */
    record SoldLot(
            long playerId,
            String lotId,
            Instant openedAt,
            long openingPrice,
            List<Map<String, Object>> bids,
            Map<String, Object> sale) {}

    /**
     * The FEAT-020 scenario on a COMPLETED auction (budget 15,000, minBid 1,000, increment 500, min 1, max 3,
     * T1 / O1 without a logo, T2 / O2 with a logo):
     * P (phone + photo, no base price) sold to T2 after bids O1 1,000 and O2 2,000 (AC-1);
     * BASE (base price 2,000) sold to T1 at its opening bid (AC-4);
     * R put up, marked unsold, made available (FEAT-019), then sold to T2 with one bid (AC-3);
     * Q (no last name, no base price), X (base price 3,000) and Y never sold (AC-2, BR-5): each is either put up and
     * marked unsold or never put up, then Complete marks it UNSOLD.
     */
    record CardScenario(
            LiveFixture f,
            long p,
            long base,
            long r,
            long q,
            long x,
            long y,
            String pPhone,
            byte[] pPhoto,
            byte[] t2Logo,
            SoldLot pLot,
            SoldLot baseLot,
            SoldLot rLot,
            Instant rFirstOpenedAt,
            Set<Long> markedUnsoldInBidding) {

        String id() {
            return f.id();
        }

        String token() {
            return f.token();
        }

        long t1() {
            return f.team(0);
        }

        long t2() {
            return f.team(1);
        }

        String t1Name() {
            return f.teamNames().get(0);
        }

        String t2Name() {
            return f.teamNames().get(1);
        }

        TestUser o1() {
            return f.owner(0);
        }

        TestUser o2() {
            return f.owner(1);
        }
    }

    static CardScenario completedCardScenario() {
        TestUser a = freshAuctioneer();
        // customDraftFixture players in order: BASE (base price 2,000), R, X (base price 3,000), Y
        LiveFixture f = customDraftFixture(
                a,
                BUDGET,
                MIN_BID,
                INCREMENT,
                null,
                MIN_PLAYERS,
                MAX_PLAYERS,
                2,
                java.util.Arrays.asList(2_000L, null, 3_000L, null));
        long base = f.player(0);
        long r = f.player(1);
        long x = f.player(2);
        long y = f.player(3);

        String pPhone = FunctionalTestSupport.freshPhone();
        Map<String, Object> pBody = validPlayerWithoutPhone("Rohit" + letters(3), "Sharma", "BATSMAN", null);
        pBody.put("phone", pPhone);
        long p = createPlayerId(f.token(), f.id(), pBody);
        byte[] pPhoto = validSmallJpeg();
        putPhoto(f.token(), f.id(), p, pPhoto, "p.jpg", "image/jpeg").then().statusCode(200);

        long q = createPlayerId(
                f.token(), f.id(), validPlayerWithoutPhone("Sachin" + letters(3), null, "ALL_ROUNDER", null));

        byte[] t2Logo = validPng();
        putLogo(f.token(), f.id(), f.team(1), t2Logo, "t2.png", "image/png").then().statusCode(200);

        start(f.token(), f.id()).then().statusCode(200);

        String o1 = f.owner(0).accessToken();
        String o2 = f.owner(1).accessToken();
        SoldLot pLot = null;
        SoldLot baseLot = null;
        SoldLot rLot = null;
        Instant rFirstOpenedAt = null;
        Set<Long> markedUnsold = new LinkedHashSet<>();

        int guard = 0;
        while (pLot == null || baseLot == null || rLot == null) {
            assertThat(++guard).as("put-up rounds").isLessThanOrEqualTo(12);
            Map<String, Object> open = stateMap(putUp(f.token(), f.id()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(open);
            long playerId = lotPlayerIdOf(open);
            Instant openedAt = instantOf(lotOf(open).get("openedAt"));
            long opening = num(lotOf(open).get("openingPrice"));

            if (playerId == p) {
                Map<String, Object> b1 = bid(o1, f.id(), lotId, 0L, 1_000L).then().statusCode(200).extract().path("$");
                assertThat(b1.get("accepted")).isEqualTo(true);
                Map<String, Object> b2 = bid(o2, f.id(), lotId, 1L, 2_000L).then().statusCode(200).extract().path("$");
                assertThat(b2.get("accepted")).isEqualTo(true);
                List<Map<String, Object>> bids = new ArrayList<>(bidsOf(b2));
                Map<String, Object> sale = sold(f.token(), f.id(), lotId, 2L).then().statusCode(200).extract().path("sale");
                pLot = new SoldLot(playerId, lotId, openedAt, opening, bids, sale);
            } else if (playerId == base) {
                Map<String, Object> b1 =
                        bid(o1, f.id(), lotId, 0L, opening).then().statusCode(200).extract().path("$");
                assertThat(b1.get("accepted")).isEqualTo(true);
                List<Map<String, Object>> bids = new ArrayList<>(bidsOf(b1));
                Map<String, Object> sale = sold(f.token(), f.id(), lotId, 1L).then().statusCode(200).extract().path("sale");
                baseLot = new SoldLot(playerId, lotId, openedAt, opening, bids, sale);
            } else if (playerId == r && rFirstOpenedAt == null) {
                rFirstOpenedAt = openedAt;
                unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
                makeAvailable(f.token(), f.id(), r).then().statusCode(200);
            } else if (playerId == r) {
                Map<String, Object> b1 =
                        bid(o2, f.id(), lotId, 0L, opening).then().statusCode(200).extract().path("$");
                assertThat(b1.get("accepted")).isEqualTo(true);
                List<Map<String, Object>> bids = new ArrayList<>(bidsOf(b1));
                Map<String, Object> sale = sold(f.token(), f.id(), lotId, 1L).then().statusCode(200).extract().path("sale");
                rLot = new SoldLot(playerId, lotId, openedAt, opening, bids, sale);
            } else {
                unsold(f.token(), f.id(), lotId, 0L).then().statusCode(200);
                markedUnsold.add(playerId);
            }
        }

        complete(f.token(), f.id()).then().statusCode(200);
        return new CardScenario(
                f, p, base, r, q, x, y, pPhone, pPhoto, t2Logo, pLot, baseLot, rLot, rFirstOpenedAt, markedUnsold);
    }
}
