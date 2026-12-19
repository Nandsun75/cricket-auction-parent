package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.FEAT015AuctionResultsFT.getMvp;
import static com.cricketauction.functional.FEAT015AuctionResultsFT.getPlayersResult;
import static com.cricketauction.functional.FEAT024PickNextPlayerFT.created;
import static com.cricketauction.functional.FEAT024PickNextPlayerFT.putUpChosen;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
import static com.cricketauction.functional.PlayerLinkTestHelper.addPlayer;
import static com.cricketauction.functional.StartAuctionTestHelper.fill;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.StartAuctionTestHelper.Setup;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers for FEAT-032 (link players who register after the auction is completed). Written from the
 * story's ACs and the earlier stories' contracts only; never imports application classes.
 * <p>
 * Every auction is run by a fresh auctioneer: auctionBody(2, 2), two teams whose owners accept, three filler players
 * without a phone and one player ("Uday") with the phone under test. The owner can hold one LIVE auction at a time,
 * so tests that need several auctions use several auctioneers.
 */
final class LinkAfterCompletionTestHelper {

    /** Price at which {@link #soldThenCompleted} sells the phone player: team 1 outbids team 0 (1,000 then 1,500). */
    static final long SALE_PRICE = 1_500L;

    private LinkAfterCompletionTestHelper() {}

    /** An auction (by a fresh auctioneer) with the phone player and the teams that could buy it. */
    record PhoneAuction(Setup setup, long playerId, String phone) {

        TestUser a() {
            return setup.a();
        }

        String token() {
            return setup.token();
        }

        String id() {
            return setup.auctionId();
        }

        long team(int i) {
            return setup.team(i);
        }

        TestUser owner(int i) {
            return setup.owner(i);
        }
    }

    /** A DRAFT auction of a fresh auctioneer holding a player with {@code phone}. */
    static PhoneAuction draftWithPhone(String phone, long daysAhead) {
        TestUser a = freshAuctioneer();
        String auctionId = createAuctionId(a.accessToken(), auctionBody(2, 2, daysAhead));
        Setup setup = fill(a, auctionId, 2, 3);
        long playerId = addPlayer(a, auctionId, "Uday", phone);
        return new PhoneAuction(setup, playerId, phone);
    }

    /** The same auction, started (200 LIVE). */
    static PhoneAuction liveWithPhone(String phone, long daysAhead) {
        PhoneAuction p = draftWithPhone(phone, daysAhead);
        start(p.token(), p.id()).then().statusCode(200);
        return p;
    }

    /** Started and completed without the phone player ever being put up (it ends UNSOLD, FEAT-010). */
    static PhoneAuction neverPutUpThenCompleted(String phone) {
        PhoneAuction p = liveWithPhone(phone, 1);
        complete(p.token(), p.id()).then().statusCode(200);
        return p;
    }

    /** The phone player is put up and marked UNSOLD, then the auction is completed. */
    static PhoneAuction unsoldThenCompleted(String phone) {
        PhoneAuction p = liveWithPhone(phone, 1);
        Map<String, Object> lot = created(putUpChosen(p.token(), p.id(), p.playerId()));
        assertThat(lotPlayerIdOf(lot)).isEqualTo(p.playerId());
        unsold(p.token(), p.id(), lotIdOf(lot), 0L).then().statusCode(200);
        complete(p.token(), p.id()).then().statusCode(200);
        return p;
    }

    /** The phone player is sold to team 1 for {@link #SALE_PRICE} after a bid by team 0, then completed. */
    static PhoneAuction soldThenCompleted(String phone) {
        PhoneAuction p = liveWithPhone(phone, 1);
        Map<String, Object> lot = created(putUpChosen(p.token(), p.id(), p.playerId()));
        assertThat(lotPlayerIdOf(lot)).isEqualTo(p.playerId());
        String lotId = lotIdOf(lot);
        bid(p.owner(0).accessToken(), p.id(), lotId, 0L, 1_000L).then().statusCode(200);
        bid(p.owner(1).accessToken(), p.id(), lotId, 1L, SALE_PRICE).then().statusCode(200);
        sold(p.token(), p.id(), lotId, 2L).then().statusCode(200);
        complete(p.token(), p.id()).then().statusCode(200);
        return p;
    }

    // ---------------------------------------------------------------- sale data snapshot (AC-3)

    /** Fields of the player read that carry the sale (FEAT-004 / FEAT-023 / FEAT-027 / FEAT-028). */
    static final List<String> SALE_FIELDS = List.of("status", "soldTeamId", "soldPrice", "retained", "captaincy");

    /**
     * Everything that shows who bought the player and for how much: the player read's sale fields, every team read,
     * the results (all players and MVP) and the player card. All read as the auctioneer.
     */
    static Map<String, Object> saleSnapshot(String token, String auctionId, long playerId, List<Long> teamIds) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        Map<String, Object> player =
                PlayerTestHelper.getPlayer(token, auctionId, playerId).then().statusCode(200).extract().path("$");
        Map<String, Object> saleFields = new LinkedHashMap<>();
        for (String field : SALE_FIELDS) {
            saleFields.put(field, player.get(field));
        }
        snapshot.put("player", saleFields);
        for (long teamId : teamIds) {
            snapshot.put("team " + teamId,
                    TeamTestHelper.getTeam(token, auctionId, teamId).then().statusCode(200).extract().path("$"));
        }
        snapshot.put("results/players",
                getPlayersResult(token, auctionId).then().statusCode(200).extract().path("$"));
        snapshot.put("results/mvp", getMvp(token, auctionId).then().statusCode(200).extract().path("$"));
        snapshot.put("card", getCard(token, auctionId, playerId).then().statusCode(200).extract().path("$"));
        return snapshot;
    }
}
