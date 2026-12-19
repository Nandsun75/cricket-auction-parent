package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.RetentionTestHelper.assertAvailableNotRetained;
import static com.cricketauction.functional.RetentionTestHelper.assertValidationFailed;
import static com.cricketauction.functional.RetentionTestHelper.fixture;
import static com.cricketauction.functional.RetentionTestHelper.release;
import static com.cricketauction.functional.RetentionTestHelper.retain;
import static com.cricketauction.functional.RetentionTestHelper.retentionAuctionBody;
import static com.cricketauction.functional.RetentionTestHelper.setMaxRetained;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.RetentionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-034 (Retention limit 0 means off: range 0..30) black-box functional tests: AC-1..AC-6, BR-1..BR-7 and edges.
 * Changes FEAT-027 BR-1 (was 1..30): 0 is valid and means retention off, shown as 0 in responses; null stays null.
 */
@Tag("FEAT-034")
class FEAT034RetentionLimitZeroFT extends FunctionalTestBase {

    private static final String AUCTIONS = AuctionTestHelper.AUCTIONS;

    private static Integer limitOf(Response response) {
        Object value = response.path("maxRetainedPerTeam");
        return value == null ? null : ((Number) value).intValue();
    }

    private static void assertLimitIs(Fixture f, Integer expected) {
        Response viewed = getAuction(f.token(), f.id());
        viewed.then().statusCode(200);
        assertThat(limitOf(viewed)).isEqualTo(expected);
    }

    // ---------------------------------------------------------------- AC-1 / BR-1 / BR-2 / BR-7

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    @Tag("BR-7")
    void createWithZeroEchoesZeroOnCreateAndDetail() {
        TestUser a = freshAuctioneer();
        Response created = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, 0));
        created.then().statusCode(201);
        assertThat(created.<Object>path("maxRetainedPerTeam")).isNotNull();
        assertThat(limitOf(created)).isEqualTo(0);
        String id = created.path("id");
        Response viewed = getAuction(a.accessToken(), id);
        viewed.then().statusCode(200);
        assertThat(viewed.<Object>path("maxRetainedPerTeam")).isNotNull();
        assertThat(limitOf(viewed)).isEqualTo(0);
        // anonymous public read shows the same
        Response anonymous = getAuction(id);
        anonymous.then().statusCode(200);
        assertThat(limitOf(anonymous)).isEqualTo(0);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void retainInAnAuctionCreatedWithZeroIsRefusedAndChangesNothing() {
        Fixture f = fixture(2, 5, 0, 1, 1);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 409, "RETENTION_NOT_ENABLED");
        assertAvailableNotRetained(f, f.player(0));
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-7")
    void createWithNullAndAbsentKeepNullAndRetainIsRefused() {
        TestUser a = freshAuctioneer();
        // absent
        Response absent = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, null));
        absent.then().statusCode(201);
        assertThat(absent.<Object>path("maxRetainedPerTeam")).isNull();
        // explicit null
        Map<String, Object> body = retentionAuctionBody(100_000L, 1_000L, 2, 5, null);
        body.put("maxRetainedPerTeam", null);
        Response explicitNull = postAuction(a.accessToken(), body);
        explicitNull.then().statusCode(201);
        assertThat(explicitNull.<Object>path("maxRetainedPerTeam")).isNull();
        assertThat(getAuction(a.accessToken(), explicitNull.<String>path("id")).<Object>path("maxRetainedPerTeam"))
                .isNull();

        // retain is refused for both (RETENTION_NOT_ENABLED)
        Fixture f = fixture(2, 5, null, 1, 1);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 409, "RETENTION_NOT_ENABLED");
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-7")
    void listShowsZeroAsZeroAndNullAsNull() {
        TestUser a = freshAuctioneer();
        Response zero = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, 0));
        zero.then().statusCode(201);
        Response none = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, null));
        none.then().statusCode(201);

        Response listed = listAuctions(a.accessToken());
        listed.then().statusCode(200);
        List<Map<String, Object>> items = listed.path("items");
        Map<String, Object> zeroItem = items.stream()
                .filter(i -> i.get("id").equals(zero.path("id")))
                .findFirst()
                .orElseThrow();
        Map<String, Object> noneItem = items.stream()
                .filter(i -> i.get("id").equals(none.path("id")))
                .findFirst()
                .orElseThrow();
        assertThat(zeroItem).as("list item of the auction saved with 0: %s", zeroItem).containsKey("maxRetainedPerTeam");
        assertThat(zeroItem.get("maxRetainedPerTeam")).isNotNull();
        assertThat(((Number) zeroItem.get("maxRetainedPerTeam")).intValue()).isEqualTo(0);
        assertThat(noneItem.get("maxRetainedPerTeam")).isNull();
    }

    // ---------------------------------------------------------------- AC-2 / BR-3

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void raisingZeroToThreeInDraftTurnsRetentionOn() {
        Fixture f = fixture(2, 5, 0, 1, 2);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 409, "RETENTION_NOT_ENABLED");

        Response raised = setMaxRetained(f, 3);
        raised.then().statusCode(200);
        assertThat(limitOf(raised)).isEqualTo(3);
        assertLimitIs(f, 3);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    void raisingNullToOneInDraftTurnsRetentionOn() {
        Fixture f = fixture(2, 5, null, 1, 1);
        setMaxRetained(f, 1).then().statusCode(200);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
    }

    // ---------------------------------------------------------------- AC-3 / BR-1 / BR-2 / BR-7

    @Test
    @Tag("AC-3")
    @Tag("BR-7")
    void editingThreeToZeroWithNoRetainedPlayersEchoesZeroAndTurnsRetentionOff() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        Response off = setMaxRetained(f, 0);
        off.then().statusCode(200);
        assertThat(off.<Object>path("maxRetainedPerTeam")).isNotNull();
        assertThat(limitOf(off)).isEqualTo(0);
        assertLimitIs(f, 0);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L), 409, "RETENTION_NOT_ENABLED");
        assertAvailableNotRetained(f, f.player(0));
    }

    @Test
    @Tag("AC-3")
    void zeroThenNullThenZeroKeepsEachValueAsSent() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        assertThat(limitOf(setMaxRetained(f, 0))).isEqualTo(0);
        assertThat(limitOf(setMaxRetained(f, null))).isNull();
        assertLimitIs(f, null);
        assertThat(limitOf(setMaxRetained(f, 0))).isEqualTo(0);
        assertLimitIs(f, 0);
    }

    @Test
    @Tag("AC-3")
    void zeroOnEditWorksAfterTheRetainedPlayersAreReleased() {
        Fixture f = fixture(2, 5, 3, 1, 2);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
        assertProblem(setMaxRetained(f, 0), 409, "VALIDATION_FAILED");

        release(f.token(), f.id(), f.team(0), f.player(0)).then().statusCode(204);
        setMaxRetained(f, 0).then().statusCode(200);
        assertLimitIs(f, 0);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L), 409, "RETENTION_NOT_ENABLED");
    }

    // ---------------------------------------------------------------- AC-4 / BR-4

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void zeroWhileATeamHasRetainedPlayersIsRefusedAndKeepsTheValue() {
        Fixture f = fixture(2, 5, 3, 2, 2);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);

        Response refused = setMaxRetained(f, 0);
        assertProblem(refused, 409, "VALIDATION_FAILED");
        assertLimitIs(f, 3);
        // the retention is untouched and the limit still applies
        assertThat(RetentionTestHelper.player(f, f.player(0)).get("retained")).isEqualTo(true);
        retain(f.token(), f.id(), f.team(1), f.player(1), 1_000L).then().statusCode(201);
    }

    @Test
    @Tag("AC-4")
    @Tag("BR-4")
    void nullWhileATeamHasRetainedPlayersIsRefusedAndKeepsTheValue() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
        assertProblem(setMaxRetained(f, null), 409, "VALIDATION_FAILED");
        assertLimitIs(f, 3);
    }

    // ---------------------------------------------------------------- AC-5 / BR-5

    @Test
    @Tag("AC-5")
    @Tag("BR-5")
    void minusOneAndThirtyOneAreRejectedOnCreate() {
        TestUser a = freshAuctioneer();
        for (int value : new int[] {-1, 31, 1_000_000}) {
            assertValidationFailed(postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 30, value)));
        }
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-5")
    void minusOneAndThirtyOneAreRejectedOnEditAndKeepTheValue() {
        Fixture f = fixture(2, 30, 2, 1, 1);
        for (int value : new int[] {-1, 31, 1_000_000}) {
            assertValidationFailed(setMaxRetained(f, value));
        }
        assertLimitIs(f, 2);
    }

    @Test
    @Tag("BR-5")
    void aboveMaxPlayersPerTeamIsRejectedOnCreateAndEdit() {
        TestUser a = freshAuctioneer();
        assertValidationFailed(postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 5, 6)));
        Fixture f = fixture(2, 5, 0, 1, 1);
        assertValidationFailed(setMaxRetained(f, 6));
        assertLimitIs(f, 0);
        // equal to max players is fine
        setMaxRetained(f, 5).then().statusCode(200);
        assertLimitIs(f, 5);
    }

    @Test
    @Tag("BR-1")
    void boundariesZeroOneAndThirtyAreAcceptedOnCreateAndEdit() {
        TestUser a = freshAuctioneer();
        for (int value : new int[] {0, 1, 30}) {
            Response created = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 2, 30, value));
            created.then().statusCode(201);
            assertThat(limitOf(created)).isEqualTo(value);
        }
        Fixture f = fixture(2, 30, null, 1, 1);
        for (int value : new int[] {0, 1, 30, 0}) {
            Response edited = setMaxRetained(f, value);
            edited.then().statusCode(200);
            assertThat(limitOf(edited)).isEqualTo(value);
            assertLimitIs(f, value);
        }
    }

    @Test
    @Tag("BR-1")
    void zeroIsValidWhenMaxPlayersPerTeamIsTheMinimum() {
        TestUser a = freshAuctioneer();
        Response created = postAuction(a.accessToken(), retentionAuctionBody(100_000L, 1_000L, 1, 1, 0));
        created.then().statusCode(201);
        assertThat(limitOf(created)).isEqualTo(0);
    }

    // ---------------------------------------------------------------- AC-6 / BR-6

    @Test
    @Tag("AC-6")
    @Tag("BR-6")
    void limitOfOneAcceptsAPlainRetainedPlayerAndRefusesASecond() {
        Fixture f = fixture(2, 5, 1, 1, 2);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L), 409, "RETENTION_LIMIT_REACHED");
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-6")
    void limitOfTwoAcceptsTwoPlainRetainedPlayersWithoutCaptaincy() {
        Fixture f = fixture(2, 5, 2, 1, 3);
        retain(f.token(), f.id(), f.team(0), f.player(0), 1_000L).then().statusCode(201);
        retain(f.token(), f.id(), f.team(0), f.player(1), 1_000L).then().statusCode(201);
        assertProblem(retain(f.token(), f.id(), f.team(0), f.player(2), 1_000L), 409, "RETENTION_LIMIT_REACHED");
    }

    // ---------------------------------------------------------------- auth, not found, concurrency, state

    @Test
    @Tag("EDGE")
    void nonOwnerCannotSetZeroAndNoTokenIsUnauthenticated() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        TestUser other = freshAuctioneer();

        Map<String, Object> body = new LinkedHashMap<>(f.body());
        body.put("maxRetainedPerTeam", 0);
        Map<String, Object> edit = editBody(body, auctionVersion(f.id()));
        assertProblem(putAuction(other.accessToken(), f.id(), edit), 403, "NOT_AUCTION_OWNER");
        assertLimitIs(f, 3);

        given().contentType(ContentType.JSON).body(edit).put(AUCTIONS + "/" + f.id())
                .then().statusCode(401);
        given().contentType(ContentType.JSON)
                .body(retentionAuctionBody(100_000L, 1_000L, 2, 5, 0))
                .post(AUCTIONS)
                .then().statusCode(401);
        assertLimitIs(f, 3);
    }

    @Test
    @Tag("EDGE")
    void sameVersionTwiceGivesConcurrentUpdateOnTheSecond() {
        Fixture f = fixture(2, 5, 3, 1, 1);
        Map<String, Object> body = new LinkedHashMap<>(f.body());
        body.put("maxRetainedPerTeam", 0);
        Map<String, Object> edit = editBody(body, auctionVersion(f.id()));
        putAuction(f.token(), f.id(), edit).then().statusCode(200);
        assertProblem(putAuction(f.token(), f.id(), edit), 409, "CONCURRENT_UPDATE");
        assertLimitIs(f, 0);
    }

    @Test
    @Tag("EDGE")
    void editOnAnUnknownAuctionIsNotFound() {
        TestUser a = freshAuctioneer();
        Map<String, Object> body = new LinkedHashMap<>(retentionAuctionBody(100_000L, 1_000L, 2, 5, 0));
        assertProblem(
                putAuction(a.accessToken(), OwnerInvitationTestHelper.unknownAuctionId(), editBody(body, 0)),
                404,
                "AUCTION_NOT_FOUND");
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void editingTheLimitInLiveOrCompletedIsLockedForZeroAndOtherValues() {
        // two accepted teams, m = 1, M = 2, limit 2, four players (as FEAT-027 startable)
        Fixture f = fixture(100_000L, 1_000L, 1, 2, 2, 2, 4, true);
        start(f.token(), f.id()).then().statusCode(200);

        assertProblem(setMaxRetained(f, 0), 409, "AUCTION_LOCKED");
        assertProblem(setMaxRetained(f, 1), 409, "AUCTION_LOCKED");
        assertLimitIs(f, 2);

        complete(f.token(), f.id()).then().statusCode(200);
        assertProblem(setMaxRetained(f, 0), 409, "AUCTION_LOCKED");
        assertLimitIs(f, 2);
    }
}
