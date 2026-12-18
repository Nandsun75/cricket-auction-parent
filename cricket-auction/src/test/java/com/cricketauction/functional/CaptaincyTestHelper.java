package com.cricketauction.functional;

import static com.cricketauction.functional.LiveBiddingTestHelper.listPlayersBySoldTeamId;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.RetentionTestHelper.retainRaw;
import static com.cricketauction.functional.RetentionTestHelper.retainedPlayerPath;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers for FEAT-028 (captain and vice-captain among retained players). Owned by the
 * functional-tester agent; never imports application classes.
 */
final class CaptaincyTestHelper {

    static final String CAPTAIN = "CAPTAIN";
    static final String VICE = "VICE_CAPTAIN";

    private CaptaincyTestHelper() {}

    /** A map entry that allows a null value (Map.entry does not). */
    static Map.Entry<Long, String> entry(long playerId, String captaincy) {
        return new java.util.AbstractMap.SimpleEntry<>(playerId, captaincy);
    }

    static Map<String, Object> captainBody(long playerId, long price, Object captaincy) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playerId", String.valueOf(playerId));
        body.put("price", price);
        body.put("captaincy", captaincy);
        return body;
    }

    /** POST …/retained with the given captaincy value ({@code null} sends an explicit null). */
    static Response retainAs(String token, Fixture f, long teamId, long playerId, long price, Object captaincy) {
        return retainRaw(token, f.id(), teamId, captainBody(playerId, price, captaincy));
    }

    static Response retainAs(String token, String auctionId, long teamId, long playerId, long price, Object captaincy) {
        return retainRaw(token, auctionId, teamId, captainBody(playerId, price, captaincy));
    }

    /** PUT …/retained/{playerId} with the price and the captaincy. */
    static Response changeTo(
            String token, String auctionId, long teamId, long playerId, long price, Object captaincy) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("price", price);
        body.put("captaincy", captaincy);
        return authed(token)
                .contentType(ContentType.JSON)
                .body(body)
                .put(retainedPlayerPath(auctionId, teamId, playerId));
    }

    /** PUT with only the price: the captaincy key is missing. */
    static Response changePriceOnly(String token, Fixture f, long teamId, long playerId, long price) {
        return authed(token)
                .contentType(ContentType.JSON)
                .body(Map.of("price", price))
                .put(retainedPlayerPath(f.id(), teamId, playerId));
    }

    static Response changeTo(String token, Fixture f, long teamId, long playerId, long price, Object captaincy) {
        return changeTo(token, f.id(), teamId, playerId, price, captaincy);
    }

    /** A retained player response (201/200 or a read): SOLD, retained, the team, the price and the captaincy. */
    static void assertRetainedWith(Map<String, Object> player, long playerId, long teamId, long price, String captaincy) {
        assertThat(((Number) player.get("id")).longValue()).isEqualTo(playerId);
        assertThat(player.get("status")).isEqualTo("SOLD");
        assertThat(player.get("retained")).isEqualTo(true);
        assertThat(((Number) player.get("soldTeamId")).longValue()).isEqualTo(teamId);
        assertThat(((Number) player.get("soldPrice")).longValue()).isEqualTo(price);
        assertCaptaincy(player, captaincy);
    }

    static Map<String, Object> assertRetainedWith(
            Response response, int status, long playerId, long teamId, long price, String captaincy) {
        assertThat(response.statusCode()).as("status of %s", response.asString()).isEqualTo(status);
        Map<String, Object> player = response.path("$");
        assertRetainedWith(player, playerId, teamId, price, captaincy);
        return player;
    }

    /** Player and squad responses always carry the key (null when none). */
    static void assertCaptaincy(Map<String, Object> player, String expected) {
        assertThat(player).as("player %s", player).containsKey("captaincy");
        assertThat(player.get("captaincy")).as("captaincy").isEqualTo(expected);
    }

    /** The squad of a team read as {@code token}: player id to captaincy; every entry must carry the key. */
    static Map<Long, String> squadCaptaincy(String token, Fixture f, long teamId) {
        List<Map<String, Object>> squad =
                listPlayersBySoldTeamId(token, f.id(), teamId).then().statusCode(200).extract().path("$");
        Map<Long, String> result = new HashMap<>();
        for (Map<String, Object> p : squad) {
            assertThat(p).as("squad entry %s", p).containsKey("captaincy");
            result.put(((Number) p.get("id")).longValue(), (String) p.get("captaincy"));
        }
        return result;
    }

    static Map<Long, String> squadCaptaincy(Fixture f, long teamId) {
        return squadCaptaincy(f.token(), f, teamId);
    }

    /** GET of one player as the auctioneer: asserts the captaincy (key always present). */
    static void assertPlayerCaptaincy(Fixture f, long playerId, String expected) {
        assertCaptaincy(RetentionTestHelper.player(f, playerId), expected);
    }
}
