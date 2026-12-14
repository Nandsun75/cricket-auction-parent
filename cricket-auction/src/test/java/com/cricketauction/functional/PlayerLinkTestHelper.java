package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.futureInstant;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared HTTP-only helpers for FEAT-021 (players linked to registered users). Written from the story's ACs and API
 * contract only; never imports application classes.
 */
final class PlayerLinkTestHelper {

    private PlayerLinkTestHelper() {}

    /** An auction created through the API, with the body it was created from and its version. */
    record CreatedAuction(String id, Map<String, Object> body, int version) {}

    /** Creates a DRAFT auction scheduled {@code hoursAhead} hours from now (distinct times give a known order). */
    static CreatedAuction draftAuction(TestUser auctioneer, long hoursAhead) {
        Map<String, Object> body = validCreateBody(
                "Linked League " + letters(6), futureInstant(hoursAhead, ChronoUnit.HOURS));
        Response created = createAuction(auctioneer.accessToken(), body);
        Integer version = created.path("version");
        return new CreatedAuction(created.path("id"), body, version == null ? 0 : version);
    }

    static String draftAuctionId(TestUser auctioneer, long hoursAhead) {
        return draftAuction(auctioneer, hoursAhead).id();
    }

    /** A valid player body (FEAT-004) with the given first name and phone; {@code phone == null} leaves it out. */
    static Map<String, Object> player(String firstName, String phone) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("firstName", firstName);
        body.put("role", "BATSMAN");
        if (phone != null) {
            body.put("phone", phone);
        }
        return body;
    }

    /** Adds a player (expects 201) and returns its id. */
    static long addPlayer(TestUser auctioneer, String auctionId, String firstName, String phone) {
        return createPlayerId(auctioneer.accessToken(), auctionId, player(firstName, phone));
    }

    // ---------------------------------------------------------------- list

    /** GET /api/v1/auctions with optional query parameters; a List value repeats the parameter. */
    static Response listAuctions(TestUser user, Map<String, ?> query) {
        RequestSpecification spec = given().auth().oauth2(user.accessToken());
        query.forEach((key, value) -> {
            if (value instanceof List<?> values) {
                spec.queryParam(key, values.toArray());
            } else {
                spec.queryParam(key, value);
            }
        });
        return spec.get(AUCTIONS);
    }

    static Response listAuctions(TestUser user) {
        return listAuctions(user, Map.of());
    }

    static List<String> ids(Response list) {
        list.then().statusCode(200);
        List<String> ids = list.path("items[*].id");
        return ids == null ? List.of() : new ArrayList<>(ids);
    }

    static List<String> listedIds(TestUser user) {
        return ids(listAuctions(user));
    }

    static List<String> listedIds(TestUser user, Map<String, ?> query) {
        return ids(listAuctions(user, query));
    }

    /** The user's list item for the auction (unfiltered list), asserting it appears exactly once. */
    static Map<String, Object> itemFor(TestUser user, String auctionId) {
        return itemFor(user, auctionId, Map.of());
    }

    static Map<String, Object> itemFor(TestUser user, String auctionId, Map<String, ?> query) {
        Response list = listAuctions(user, query);
        list.then().statusCode(200);
        List<Map<String, Object>> items = list.path("items");
        List<Map<String, Object>> matches =
                items.stream().filter(m -> auctionId.equals(m.get("id"))).toList();
        assertThat(matches).as("auction %s listed exactly once for %s", auctionId, user.fullName()).hasSize(1);
        return matches.get(0);
    }

    static void assertListed(TestUser user, String auctionId) {
        assertThat(listedIds(user)).as("list of %s", user.fullName()).contains(auctionId);
    }

    static void assertNotListed(TestUser user, String auctionId) {
        assertThat(listedIds(user)).as("list of %s", user.fullName()).doesNotContain(auctionId);
    }

    /** AC-1 shape: a plain linked-player item. */
    static void assertPlayerOnlyItem(Map<String, Object> item) {
        assertThat(item.get("myRoles")).isEqualTo(List.of("PLAYER"));
        assertThat(item).containsEntry("myTeam", null);
        assertThat(item.get("canManage")).isEqualTo(false);
        assertThat(item).doesNotContainKey("actionItems").doesNotContainKey("startReadiness");
    }

    // ---------------------------------------------------------------- phones

    /** The user's 10-digit number with its first digit replaced by 0 (AC-3's "0876500011" shape). */
    static String zeroLed(TestUser user) {
        return "0" + user.phone().substring(1);
    }

    /** The first five digits of the user's number (AC-3's "98765" shape). */
    static String firstFive(TestUser user) {
        return user.phone().substring(0, 5);
    }
}
