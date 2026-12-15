package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.AUCTIONS;
import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.FEAT019MakePlayerAvailableFT.makeAvailable;
import static com.cricketauction.functional.LiveBiddingTestHelper.bid;
import static com.cricketauction.functional.LiveBiddingTestHelper.sold;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.lotAuctionBody;
import static com.cricketauction.functional.LiveLotTestHelper.lotIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotOf;
import static com.cricketauction.functional.LiveLotTestHelper.lotPlayerIdOf;
import static com.cricketauction.functional.LiveLotTestHelper.putUp;
import static com.cricketauction.functional.LiveLotTestHelper.stateMap;
import static com.cricketauction.functional.LiveLotTestHelper.unsold;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.authed;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.photoPath;
import static com.cricketauction.functional.PlayerTestHelper.putPhoto;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static com.cricketauction.functional.PlayerTestHelper.validPng;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamLogoTestHelper.logoPath;
import static com.cricketauction.functional.TeamLogoTestHelper.putLogo;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-015 (Auction results: MVP and all players) black-box functional tests covering AC-1..AC-10 and BR-1..BR-8:
 * 409 {@code AUCTION_NOT_COMPLETED} on DRAFT and LIVE auctions, empty MVP and UNSOLD all-players list without
 * {@code basePrice} or {@code phone}, public read parity across anonymous/unrelated/owner/auctioneer, 401 on
 * invalid/malformed tokens, 404 on unknown/numeric/deleted auctions, real-sale MVP ordering with {@code soldAt}
 * tie-breaking and consecutive ranks, all-players creation ordering, UNSOLD after bidding / FEAT-019 make-available /
 * never put up, paging across pages with continuous ranks and defaults, paging validation, BR-8 check order, and
 * team {@code logoUrl} retrieval.
 */
@Tag("FEAT-015")
class FEAT015AuctionResultsFT extends FunctionalTestBase {

    private static final long RESULTS_BUDGET = 200_000L;
    private static final long RESULTS_MIN_BID = 1_000L;
    private static final long RESULTS_INCREMENT = 500L;
    private static final int RESULTS_MIN_PLAYERS = 1;
    private static final int RESULTS_MAX_PLAYERS = 3;

    private static final String NOT_COMPLETED_TYPE = "https://cricketauction.dev/problems/auction-not-completed";
    private static final String NOT_COMPLETED_DETAIL = "Results are available after the auction is completed.";

    private static final List<String> PAGED_ENVELOPE_KEYS = List.of("items", "page", "size", "totalElements");
    private static final List<String> MVP_ITEM_KEYS =
            List.of("rank", "playerId", "firstName", "lastName", "role", "photoUrl", "soldPrice", "soldTeam");
    private static final List<String> PLAYER_RESULT_ITEM_KEYS =
            List.of("playerId", "firstName", "lastName", "role", "photoUrl", "result", "soldPrice", "soldTeam");
    private static final List<String> SOLD_TEAM_KEYS = List.of("id", "name", "logoUrl");

    // ------------------------------------------------------------------ shared HTTP helpers

    static String mvpPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/results/mvp";
    }

    static String playersResultPath(String auctionId) {
        return AUCTIONS + "/" + auctionId + "/results/players";
    }

    static Response getMvp(String token, String auctionId) {
        return authed(token).get(mvpPath(auctionId));
    }

    static Response getMvp(String token, String auctionId, Object page, Object size) {
        RequestSpecification spec = authed(token);
        if (page != null) {
            spec.queryParam("page", page);
        }
        if (size != null) {
            spec.queryParam("size", size);
        }
        return spec.get(mvpPath(auctionId));
    }

    static Response getPlayersResult(String token, String auctionId) {
        return authed(token).get(playersResultPath(auctionId));
    }

    static Response getPlayersResult(String token, String auctionId, Object page, Object size) {
        RequestSpecification spec = authed(token);
        if (page != null) {
            spec.queryParam("page", page);
        }
        if (size != null) {
            spec.queryParam("size", size);
        }
        return spec.get(playersResultPath(auctionId));
    }

    // ------------------------------------------------------------------ fixture & plan helpers

    record PlayerSpec(String firstName, String lastName, String role, Long basePrice, String phone, byte[] jpegPhoto) {}

    record ResultsFixture(
            TestUser a,
            String auctionId,
            TestUser o1,
            TestUser o2,
            long t1Id,
            String t1Name,
            byte[] t1LogoPng,
            long t2Id,
            String t2Name,
            List<Long> playerIds,
            List<PlayerSpec> playerSpecs) {

        String token() {
            return a.accessToken();
        }

        long player(int i) {
            return playerIds.get(i);
        }

        PlayerSpec spec(int i) {
            return playerSpecs.get(i);
        }
    }

    static ResultsFixture createDraftResultsFixture(List<PlayerSpec> playerSpecs) {
        TestUser a = freshAuctioneer();
        Map<String, Object> body = lotAuctionBody(
                RESULTS_BUDGET,
                RESULTS_MIN_BID,
                RESULTS_INCREMENT,
                null,
                RESULTS_MIN_PLAYERS,
                RESULTS_MAX_PLAYERS);
        String auctionId = createAuctionId(a.accessToken(), body);

        TestUser o1 = freshOwner();
        TestUser o2 = freshOwner();
        String t1Name = "Hyderabad Hawks " + letters(4);
        String t2Name = "Mumbai Kings " + letters(4);
        long t1Id = createTeamId(a.accessToken(), auctionId, t1Name, o1.phone());
        long t2Id = createTeamId(a.accessToken(), auctionId, t2Name, o2.phone());
        accept(o1.accessToken(), auctionId, t1Id).then().statusCode(200);
        accept(o2.accessToken(), auctionId, t2Id).then().statusCode(200);

        byte[] t1Logo = validPng();
        putLogo(a.accessToken(), auctionId, t1Id, t1Logo, "t1-logo.png", "image/png")
                .then()
                .statusCode(200);

        List<Long> playerIds = new ArrayList<>();
        for (PlayerSpec spec : playerSpecs) {
            Map<String, Object> pBody =
                    validPlayerWithoutPhone(spec.firstName(), spec.lastName(), spec.role(), spec.basePrice());
            if (spec.phone() != null) {
                pBody.put("phone", spec.phone());
            }
            long playerId = createPlayerId(a.accessToken(), auctionId, pBody);
            if (spec.jpegPhoto() != null) {
                putPhoto(a.accessToken(), auctionId, playerId, spec.jpegPhoto(), "player.jpg", "image/jpeg")
                        .then()
                        .statusCode(200);
            }
            playerIds.add(playerId);
        }

        return new ResultsFixture(a, auctionId, o1, o2, t1Id, t1Name, t1Logo, t2Id, t2Name, playerIds, playerSpecs);
    }

    /**
     * Executes a planned set of live lots against random put-up (FEAT-007 / FEAT-023): for each playerId mapped to a
     * non-null {@link TestUser}, that owner bids the lot's opening price and A sells; for {@code null}, A marks the
     * lot UNSOLD. Returns the sold player IDs in the exact chronological order they were sold.
     */
    private static List<Long> runSalePlan(ResultsFixture f, Map<Long, TestUser> buyerByPlayerId) {
        List<Long> soldOrder = new ArrayList<>();
        int remaining = buyerByPlayerId.size();
        for (int i = 0; i < remaining; i++) {
            Map<String, Object> open =
                    stateMap(putUp(f.token(), f.auctionId()).then().statusCode(201).extract().response());
            String lotId = lotIdOf(open);
            long playerId = lotPlayerIdOf(open);
            long openingPrice = ((Number) lotOf(open).get("openingPrice")).longValue();

            assertThat(buyerByPlayerId)
                    .as("put-up player %d must be in sale plan", playerId)
                    .containsKey(playerId);
            TestUser buyer = buyerByPlayerId.get(playerId);
            if (buyer == null) {
                unsold(f.token(), f.auctionId(), lotId, 0L).then().statusCode(200);
            } else {
                bid(buyer.accessToken(), f.auctionId(), lotId, 0L, openingPrice)
                        .then()
                        .statusCode(200);
                sold(f.token(), f.auctionId(), lotId, 1L).then().statusCode(200);
                soldOrder.add(playerId);
                // Ensure strictly distinct sold_at timestamps across sequential sales for tie-breaking assertions
                sleepMillis(30);
            }
        }
        return soldOrder;
    }

    // ------------------------------------------------------------------ contract assertions

    private static void assertAuctionNotCompleted(Response response) {
        assertProblem(response, 409, "AUCTION_NOT_COMPLETED");
        assertThat((String) response.path("type")).isEqualTo(NOT_COMPLETED_TYPE);
        assertThat((String) response.path("title")).isEqualTo("Conflict");
        assertThat(((Number) response.path("status")).intValue()).isEqualTo(409);
        assertThat((String) response.path("detail")).isEqualTo(NOT_COMPLETED_DETAIL);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> assertPagedEnvelope(
            Response response, int expectedPage, int expectedSize, int expectedTotalElements) {
        response.then().statusCode(200);
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys(PAGED_ENVELOPE_KEYS);
        assertThat(((Number) body.get("page")).intValue()).isEqualTo(expectedPage);
        assertThat(((Number) body.get("size")).intValue()).isEqualTo(expectedSize);
        assertThat(((Number) body.get("totalElements")).intValue()).isEqualTo(expectedTotalElements);
        return (List<Map<String, Object>>) body.get("items");
    }

    @SuppressWarnings("unchecked")
    private static void assertMvpItem(
            Map<String, Object> item,
            int expectedRank,
            long expectedPlayerId,
            PlayerSpec expectedSpec,
            String expectedPhotoUrl,
            long expectedSoldPrice,
            long expectedTeamId,
            String expectedTeamName,
            String expectedLogoUrl) {
        assertThat(item).containsOnlyKeys(MVP_ITEM_KEYS);
        assertThat(item).doesNotContainKeys("basePrice", "phone");
        assertThat(((Number) item.get("rank")).intValue()).isEqualTo(expectedRank);
        assertThat(((Number) item.get("playerId")).longValue()).isEqualTo(expectedPlayerId);
        assertThat(item.get("firstName")).isEqualTo(expectedSpec.firstName());
        assertThat(item.get("lastName")).isEqualTo(expectedSpec.lastName());
        assertThat(item.get("role")).isEqualTo(expectedSpec.role());
        assertThat(item.get("photoUrl")).isEqualTo(expectedPhotoUrl);
        assertThat(((Number) item.get("soldPrice")).longValue()).isEqualTo(expectedSoldPrice);

        Map<String, Object> team = (Map<String, Object>) item.get("soldTeam");
        assertThat(team).isNotNull().containsOnlyKeys(SOLD_TEAM_KEYS);
        assertThat(((Number) team.get("id")).longValue()).isEqualTo(expectedTeamId);
        assertThat(team.get("name")).isEqualTo(expectedTeamName);
        assertThat(team.get("logoUrl")).isEqualTo(expectedLogoUrl);
    }

    @SuppressWarnings("unchecked")
    private static void assertPlayerResultItem(
            Map<String, Object> item,
            long expectedPlayerId,
            PlayerSpec expectedSpec,
            String expectedPhotoUrl,
            String expectedResult,
            Long expectedSoldPrice,
            Long expectedTeamId,
            String expectedTeamName,
            String expectedLogoUrl) {
        assertThat(item).containsOnlyKeys(PLAYER_RESULT_ITEM_KEYS);
        assertThat(item).doesNotContainKeys("basePrice", "phone");
        assertThat(((Number) item.get("playerId")).longValue()).isEqualTo(expectedPlayerId);
        assertThat(item.get("firstName")).isEqualTo(expectedSpec.firstName());
        assertThat(item.get("lastName")).isEqualTo(expectedSpec.lastName());
        assertThat(item.get("role")).isEqualTo(expectedSpec.role());
        assertThat(item.get("photoUrl")).isEqualTo(expectedPhotoUrl);
        assertThat(item.get("result")).isEqualTo(expectedResult);

        if (expectedSoldPrice == null) {
            assertThat(item.get("soldPrice")).isNull();
        } else {
            assertThat(((Number) item.get("soldPrice")).longValue()).isEqualTo(expectedSoldPrice);
        }

        if (expectedTeamId == null) {
            assertThat(item.get("soldTeam")).isNull();
        } else {
            Map<String, Object> team = (Map<String, Object>) item.get("soldTeam");
            assertThat(team).isNotNull().containsOnlyKeys(SOLD_TEAM_KEYS);
            assertThat(((Number) team.get("id")).longValue()).isEqualTo(expectedTeamId);
            assertThat(team.get("name")).isEqualTo(expectedTeamName);
            assertThat(team.get("logoUrl")).isEqualTo(expectedLogoUrl);
        }
    }

    private static void assertNoPhonesInRawBody(Response response, ResultsFixture f, String... extraPhones) {
        String raw = response.asString();
        assertThat(raw).doesNotContain(f.a().phone());
        assertThat(raw).doesNotContain(f.o1().phone());
        assertThat(raw).doesNotContain(f.o2().phone());
        for (PlayerSpec spec : f.playerSpecs()) {
            if (spec.phone() != null) {
                assertThat(raw).doesNotContain(spec.phone());
            }
        }
        for (String phone : extraPhones) {
            if (phone != null) {
                assertThat(raw).doesNotContain(phone);
            }
        }
    }

    private static List<PlayerSpec> fourStandardPlayers() {
        return List.of(
                new PlayerSpec("Rohit" + letters(3), "Sharma", "BATSMAN", 2_000L, null, null),
                new PlayerSpec("Jasprit" + letters(3), "Bumrah", "BOWLER", null, null, null),
                new PlayerSpec("Hardik" + letters(3), "Pandya", "ALL_ROUNDER", null, null, null),
                new PlayerSpec("Rishabh" + letters(3), "Pant", "WICKET_KEEPER", null, null, null));
    }

    // ------------------------------------------------------------------ AC-1 & BR-2: DRAFT and LIVE -> 409

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void draftAndLiveAuctionsReturn409AuctionNotCompletedOnBothEndpointsForAllCallers() {
        ResultsFixture draft = createDraftResultsFixture(fourStandardPlayers());
        ResultsFixture live = createDraftResultsFixture(fourStandardPlayers());
        start(live.token(), live.auctionId()).then().statusCode(200);
        TestUser unrelatedB = registerUserAccount("Bala", "Menon");

        // DRAFT: anonymous, B, O1, A all receive 409 AUCTION_NOT_COMPLETED on both endpoints
        for (String token : new String[] {null, unrelatedB.accessToken(), draft.o1().accessToken(), draft.token()}) {
            String reqMvp = "ft-feat015-draft-mvp-" + letters(4);
            Response mvpRes = authed(token).header("X-Request-Id", reqMvp).get(mvpPath(draft.auctionId()));
            assertAuctionNotCompleted(mvpRes);
            assertThat(mvpRes.header("X-Request-Id")).isEqualTo(reqMvp);
            assertThat((String) mvpRes.path("requestId")).isEqualTo(reqMvp);

            String reqPlayers = "ft-feat015-draft-players-" + letters(4);
            Response playersRes =
                    authed(token).header("X-Request-Id", reqPlayers).get(playersResultPath(draft.auctionId()));
            assertAuctionNotCompleted(playersRes);
            assertThat(playersRes.header("X-Request-Id")).isEqualTo(reqPlayers);
            assertThat((String) playersRes.path("requestId")).isEqualTo(reqPlayers);
        }

        // LIVE (no open lot): anonymous, B, O1, A all receive 409 AUCTION_NOT_COMPLETED on both endpoints
        for (String token : new String[] {null, unrelatedB.accessToken(), live.o1().accessToken(), live.token()}) {
            assertAuctionNotCompleted(getMvp(token, live.auctionId()));
            assertAuctionNotCompleted(getPlayersResult(token, live.auctionId()));
        }

        // LIVE (with an open lot): still 409 AUCTION_NOT_COMPLETED
        putUp(live.token(), live.auctionId()).then().statusCode(201);
        assertAuctionNotCompleted(getMvp(null, live.auctionId()));
        assertAuctionNotCompleted(getPlayersResult(live.token(), live.auctionId()));
    }

    // ------------------------------------------------------------------ AC-2 & BR-3/BR-4/BR-5: COMPLETED with nothing sold

    @Test
    @Tag("AC-2")
    @Tag("BR-3")
    @Tag("BR-4")
    @Tag("BR-5")
    void completedWithNothingSoldReturnsEmptyMvpAndAllUnsoldPlayersWithoutBasePriceOrPhone() {
        String p1Phone = freshPhone();
        byte[] p1Photo = validSmallJpeg();
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("Rohit" + letters(3), "Sharma", "BATSMAN", 2_000L, p1Phone, p1Photo),
                new PlayerSpec("Sachin" + letters(3), null, "ALL_ROUNDER", null, null, null),
                new PlayerSpec("Jasprit" + letters(3), "Bumrah", "BOWLER", null, null, null),
                new PlayerSpec("Rishabh" + letters(3), "Pant", "WICKET_KEEPER", null, null, null));

        ResultsFixture f = createDraftResultsFixture(specs);
        start(f.token(), f.auctionId()).then().statusCode(200);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        // GET /results/mvp -> 200 { items: [], page: 0, size: 20, totalElements: 0 }
        Response mvpAnon = getMvp(null, f.auctionId());
        List<Map<String, Object>> mvpItems = assertPagedEnvelope(mvpAnon, 0, 20, 0);
        assertThat(mvpItems).isEmpty();

        Response mvpOwner = getMvp(f.token(), f.auctionId());
        assertThat(assertPagedEnvelope(mvpOwner, 0, 20, 0)).isEmpty();

        // GET /results/players as owner A -> P1..P4 in creation order, all UNSOLD, no basePrice or phone
        Response playersRes = getPlayersResult(f.token(), f.auctionId());
        List<Map<String, Object>> items = assertPagedEnvelope(playersRes, 0, 20, 4);
        assertThat(items).hasSize(4);

        String expectedP1PhotoUrl = photoPath(f.auctionId(), f.player(0));
        assertPlayerResultItem(items.get(0), f.player(0), f.spec(0), expectedP1PhotoUrl, "UNSOLD", null, null, null, null);
        assertPlayerResultItem(items.get(1), f.player(1), f.spec(1), null, "UNSOLD", null, null, null, null);
        assertPlayerResultItem(items.get(2), f.player(2), f.spec(2), null, "UNSOLD", null, null, null, null);
        assertPlayerResultItem(items.get(3), f.player(3), f.spec(3), null, "UNSOLD", null, null, null, null);

        assertNoPhonesInRawBody(playersRes, f, p1Phone);

        // P1 photoUrl is directly fetchable and returns the uploaded JPEG bytes
        Response photoRes = given().get(expectedP1PhotoUrl);
        photoRes.then().statusCode(200).contentType("image/jpeg");
        assertThat(photoRes.asByteArray()).isEqualTo(p1Photo);
    }

    // ------------------------------------------------------------------ AC-3 & BR-1: public reads, 401, 404

    @Test
    @Tag("AC-3")
    @Tag("BR-1")
    void publicReadsReturnIdenticalBodiesForAnonymousUnrelatedUserTeamOwnerAndAuctioneer() {
        String p1Phone = freshPhone();
        byte[] p1Photo = validSmallJpeg();
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("Virat" + letters(3), "Kohli", "BATSMAN", 50_000L, p1Phone, p1Photo),
                new PlayerSpec("Shubman" + letters(3), null, "BATSMAN", 1_000L, null, null),
                new PlayerSpec("Ravindra" + letters(3), "Jadeja", "ALL_ROUNDER", 1_000L, null, null),
                new PlayerSpec("KL" + letters(3), "Rahul", "WICKET_KEEPER", 1_000L, null, null));

        ResultsFixture f = createDraftResultsFixture(specs);
        start(f.token(), f.auctionId()).then().statusCode(200);

        Map<Long, TestUser> plan = new LinkedHashMap<>();
        plan.put(f.player(0), f.o1());
        plan.put(f.player(1), null);
        plan.put(f.player(2), null);
        plan.put(f.player(3), null);
        runSalePlan(f, plan);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        TestUser unrelatedB = registerUserAccount("Bala", "Nair");

        String reqId = "ft-feat015-ac3-public";
        Response mvpAnon = authed(null).header("X-Request-Id", reqId).get(mvpPath(f.auctionId()));
        mvpAnon.then().statusCode(200);
        assertThat(mvpAnon.header("X-Request-Id")).isEqualTo(reqId);
        Map<String, Object> mvpAnonBody = mvpAnon.path("$");
        assertNoPhonesInRawBody(mvpAnon, f, p1Phone);

        Map<String, Object> playersAnonBody =
                getPlayersResult(null, f.auctionId()).then().statusCode(200).extract().path("$");

        for (TestUser caller : List.of(unrelatedB, f.o1(), f.o2(), f.a())) {
            Map<String, Object> mvpCaller =
                    getMvp(caller.accessToken(), f.auctionId()).then().statusCode(200).extract().path("$");
            assertThat(mvpCaller).isEqualTo(mvpAnonBody);

            Map<String, Object> playersCaller =
                    getPlayersResult(caller.accessToken(), f.auctionId()).then().statusCode(200).extract().path("$");
            assertThat(playersCaller).isEqualTo(playersAnonBody);
        }
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-1")
    void invalidAndMalformedBearerTokensReturn401UnauthenticatedOnBothEndpoints() throws Exception {
        ResultsFixture f = createDraftResultsFixture(fourStandardPlayers());
        start(f.token(), f.auctionId()).then().statusCode(200);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        List<String> badHeaders = List.of(
                "Bearer abc.def.ghi",
                "Bearer ",
                "Bearer " + wrongKeyToken(f.token()),
                "Bearer " + wrongIssuerToken(f.token()),
                "Bearer " + alteredPayloadToken(f.token()));

        for (String header : badHeaders) {
            Response mvpRes = given().header("Authorization", header).get(mvpPath(f.auctionId()));
            assertProblem(mvpRes, 401, "UNAUTHENTICATED");

            Response playersRes = given().header("Authorization", header).get(playersResultPath(f.auctionId()));
            assertProblem(playersRes, 401, "UNAUTHENTICATED");
        }
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-1")
    void unknownNumericAndDeletedAuctionIdsReturn404AuctionNotFoundOnBothEndpoints() {
        ResultsFixture deleted = createDraftResultsFixture(fourStandardPlayers());
        deleteAuction(deleted.token(), deleted.auctionId()).then().statusCode(204);

        for (String badId : List.of(unknownAuctionId(), "1", deleted.auctionId())) {
            assertProblem(getMvp(null, badId), 404, "AUCTION_NOT_FOUND");
            assertProblem(getMvp(deleted.token(), badId), 404, "AUCTION_NOT_FOUND");
            assertProblem(getPlayersResult(null, badId), 404, "AUCTION_NOT_FOUND");
            assertProblem(getPlayersResult(deleted.token(), badId), 404, "AUCTION_NOT_FOUND");
        }
    }

    // ------------------------------------------------------------------ AC-4, AC-5, AC-10 & BR-3/BR-4/BR-5

    @Test
    @Tag("AC-4")
    @Tag("AC-5")
    @Tag("AC-10")
    @Tag("BR-3")
    @Tag("BR-4")
    @Tag("BR-5")
    void mvpOrderTiesBySoldAtAllPlayersCreationOrderAndTeamLogoUrl() {
        String p1Phone = freshPhone();
        byte[] p1Photo = validSmallJpeg();
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("Rohit" + letters(3), "Sharma", "BATSMAN", 50_000L, p1Phone, p1Photo),
                new PlayerSpec("Jasprit" + letters(3), "Bumrah", "BOWLER", 80_000L, null, null),
                new PlayerSpec("Suryakumar" + letters(3), "Yadav", "BATSMAN", 50_000L, null, null),
                new PlayerSpec("Kuldeep" + letters(3), "Yadav", "BOWLER", 1_000L, null, null));

        ResultsFixture f = createDraftResultsFixture(specs);
        start(f.token(), f.auctionId()).then().statusCode(200);

        // AC-4 plan: P1 (50k -> T1), P2 (80k -> T2), P3 (50k -> T2), P4 (1k -> unsold)
        Map<Long, TestUser> plan = new LinkedHashMap<>();
        plan.put(f.player(0), f.o1());
        plan.put(f.player(1), f.o2());
        plan.put(f.player(2), f.o2());
        plan.put(f.player(3), null);
        List<Long> soldOrder = runSalePlan(f, plan);
        assertThat(soldOrder).hasSize(3);

        // Determine actual chronological sale order between the two tied 50,000 sales (P1 and P3)
        List<Long> tied50kOrder = soldOrder.stream()
                .filter(id -> id == f.player(0) || id == f.player(2))
                .toList();
        assertThat(tied50kOrder).hasSize(2);

        complete(f.token(), f.auctionId()).then().statusCode(200);

        String expectedT1LogoUrl = logoPath(f.auctionId(), f.t1Id());
        String expectedP1PhotoUrl = photoPath(f.auctionId(), f.player(0));

        // AC-4: GET /results/mvp
        Response mvpRes = getMvp(null, f.auctionId());
        List<Map<String, Object>> mvpItems = assertPagedEnvelope(mvpRes, 0, 20, 3);
        assertThat(mvpItems).hasSize(3);
        assertNoPhonesInRawBody(mvpRes, f, p1Phone);

        // Rank 1: P2 (80,000, T2 with logoUrl = null)
        assertMvpItem(mvpItems.get(0), 1, f.player(1), f.spec(1), null, 80_000L, f.t2Id(), f.t2Name(), null);

        // Ranks 2 and 3: P1 and P3 (50,000 each) in actual soldAt ASC order, consecutive ranks (2, 3)
        for (int idx = 0; idx < 2; idx++) {
            int expectedRank = idx + 2;
            long tiedPlayerId = tied50kOrder.get(idx);
            if (tiedPlayerId == f.player(0)) {
                assertMvpItem(
                        mvpItems.get(idx + 1),
                        expectedRank,
                        f.player(0),
                        f.spec(0),
                        expectedP1PhotoUrl,
                        50_000L,
                        f.t1Id(),
                        f.t1Name(),
                        expectedT1LogoUrl);
            } else {
                assertMvpItem(
                        mvpItems.get(idx + 1),
                        expectedRank,
                        f.player(2),
                        f.spec(2),
                        null,
                        50_000L,
                        f.t2Id(),
                        f.t2Name(),
                        null);
            }
        }

        // P4 (unsold) must not appear in MVP list
        List<Long> mvpPlayerIds = mvpItems.stream()
                .map(m -> ((Number) m.get("playerId")).longValue())
                .toList();
        assertThat(mvpPlayerIds).doesNotContain(f.player(3));

        // AC-5: GET /results/players -> exact creation order P1..P4
        Response playersRes = getPlayersResult(null, f.auctionId());
        List<Map<String, Object>> playerItems = assertPagedEnvelope(playersRes, 0, 20, 4);
        assertThat(playerItems).hasSize(4);
        assertNoPhonesInRawBody(playersRes, f, p1Phone);

        assertPlayerResultItem(
                playerItems.get(0),
                f.player(0),
                f.spec(0),
                expectedP1PhotoUrl,
                "SOLD",
                50_000L,
                f.t1Id(),
                f.t1Name(),
                expectedT1LogoUrl);
        assertPlayerResultItem(
                playerItems.get(1), f.player(1), f.spec(1), null, "SOLD", 80_000L, f.t2Id(), f.t2Name(), null);
        assertPlayerResultItem(
                playerItems.get(2), f.player(2), f.spec(2), null, "SOLD", 50_000L, f.t2Id(), f.t2Name(), null);
        assertPlayerResultItem(
                playerItems.get(3), f.player(3), f.spec(3), null, "UNSOLD", null, null, null, null);

        // AC-10: soldTeam.logoUrl returned in both lists equals /api/v1/auctions/{id}/teams/{T1}/logo and serves the image
        @SuppressWarnings("unchecked")
        String mvpP1LogoUrl = (String) mvpItems.stream()
                .filter(m -> ((Number) m.get("playerId")).longValue() == f.player(0))
                .findFirst()
                .map(m -> ((Map<String, Object>) m.get("soldTeam")).get("logoUrl"))
                .orElseThrow();
        @SuppressWarnings("unchecked")
        String playersP1LogoUrl =
                (String) ((Map<String, Object>) playerItems.get(0).get("soldTeam")).get("logoUrl");

        assertThat(mvpP1LogoUrl).isEqualTo(expectedT1LogoUrl);
        assertThat(playersP1LogoUrl).isEqualTo(expectedT1LogoUrl);

        Response logoRes = given().get(mvpP1LogoUrl);
        logoRes.then().statusCode(200).contentType("image/png");
        assertThat(logoRes.asByteArray()).isEqualTo(f.t1LogoPng());
    }

    // ------------------------------------------------------------------ AC-6 & BR-4: unsold paths before Complete

    @Test
    @Tag("AC-6")
    @Tag("BR-4")
    void unsoldInBiddingMadeAvailableAgainAndNeverPutUpAllShowUnsoldAfterComplete() {
        ResultsFixture f = createDraftResultsFixture(fourStandardPlayers());
        start(f.token(), f.auctionId()).then().statusCode(200);

        // 1st random player: put up and marked UNSOLD during bidding
        Map<String, Object> lot1 =
                stateMap(putUp(f.token(), f.auctionId()).then().statusCode(201).extract().response());
        unsold(f.token(), f.auctionId(), lotIdOf(lot1), 0L).then().statusCode(200);

        // 2nd random player: put up, marked UNSOLD, then made AVAILABLE again via FEAT-019 and never sold
        Map<String, Object> lot2 =
                stateMap(putUp(f.token(), f.auctionId()).then().statusCode(201).extract().response());
        long reAvailablePlayerId = lotPlayerIdOf(lot2);
        unsold(f.token(), f.auctionId(), lotIdOf(lot2), 0L).then().statusCode(200);
        makeAvailable(f.token(), f.auctionId(), reAvailablePlayerId).then().statusCode(200);

        // Remaining 2 players are never put up; complete auction
        complete(f.token(), f.auctionId()).then().statusCode(200);

        // All 4 show UNSOLD with null soldPrice and soldTeam in creation order; MVP list is empty
        List<Map<String, Object>> playerItems = assertPagedEnvelope(getPlayersResult(null, f.auctionId()), 0, 20, 4);
        assertThat(playerItems).hasSize(4);
        for (int i = 0; i < 4; i++) {
            assertPlayerResultItem(
                    playerItems.get(i), f.player(i), f.spec(i), null, "UNSOLD", null, null, null, null);
        }

        List<Map<String, Object>> mvpItems = assertPagedEnvelope(getMvp(null, f.auctionId()), 0, 20, 0);
        assertThat(mvpItems).isEmpty();
    }

    // ------------------------------------------------------------------ AC-7 & BR-3/BR-6: MVP paging

    @Test
    @Tag("AC-7")
    @Tag("BR-3")
    @Tag("BR-6")
    void mvpPagingAcrossPagesMaintainsContinuousRanksAndReturnsEmptyPastEnd() {
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("P1" + letters(3), "One", "BATSMAN", 10_000L, null, null),
                new PlayerSpec("P2" + letters(3), "Two", "BOWLER", 20_000L, null, null),
                new PlayerSpec("P3" + letters(3), "Three", "ALL_ROUNDER", 30_000L, null, null),
                new PlayerSpec("P4" + letters(3), "Four", "WICKET_KEEPER", 40_000L, null, null),
                new PlayerSpec("P5" + letters(3), "Five", "BATSMAN", 50_000L, null, null));

        ResultsFixture f = createDraftResultsFixture(specs);
        start(f.token(), f.auctionId()).then().statusCode(200);

        // 3 sold to T1 (P5=50k, P3=30k, P1=10k -> 90k <= 200k), 2 sold to T2 (P4=40k, P2=20k -> 60k <= 200k)
        Map<Long, TestUser> plan = new LinkedHashMap<>();
        plan.put(f.player(0), f.o1());
        plan.put(f.player(1), f.o2());
        plan.put(f.player(2), f.o1());
        plan.put(f.player(3), f.o2());
        plan.put(f.player(4), f.o1());
        runSalePlan(f, plan);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        String t1LogoUrl = logoPath(f.auctionId(), f.t1Id());

        // page=0&size=2 -> (50k rank 1, 40k rank 2)
        List<Map<String, Object>> page0 = assertPagedEnvelope(getMvp(null, f.auctionId(), 0, 2), 0, 2, 5);
        assertThat(page0).hasSize(2);
        assertMvpItem(page0.get(0), 1, f.player(4), f.spec(4), null, 50_000L, f.t1Id(), f.t1Name(), t1LogoUrl);
        assertMvpItem(page0.get(1), 2, f.player(3), f.spec(3), null, 40_000L, f.t2Id(), f.t2Name(), null);

        // page=1&size=2 -> (30k rank 3, 20k rank 4)
        List<Map<String, Object>> page1 = assertPagedEnvelope(getMvp(null, f.auctionId(), 1, 2), 1, 2, 5);
        assertThat(page1).hasSize(2);
        assertMvpItem(page1.get(0), 3, f.player(2), f.spec(2), null, 30_000L, f.t1Id(), f.t1Name(), t1LogoUrl);
        assertMvpItem(page1.get(1), 4, f.player(1), f.spec(1), null, 20_000L, f.t2Id(), f.t2Name(), null);

        // page=2&size=2 -> (10k rank 5)
        List<Map<String, Object>> page2 = assertPagedEnvelope(getMvp(null, f.auctionId(), 2, 2), 2, 2, 5);
        assertThat(page2).hasSize(1);
        assertMvpItem(page2.get(0), 5, f.player(0), f.spec(0), null, 10_000L, f.t1Id(), f.t1Name(), t1LogoUrl);

        // page=3&size=2 -> empty page past end
        List<Map<String, Object>> page3 = assertPagedEnvelope(getMvp(null, f.auctionId(), 3, 2), 3, 2, 5);
        assertThat(page3).isEmpty();

        // Boundary valid sizes: size=1 at page=4 -> rank 5; size=100 -> all 5; default -> page=0, size=20
        List<Map<String, Object>> singleLast = assertPagedEnvelope(getMvp(null, f.auctionId(), 4, 1), 4, 1, 5);
        assertThat(singleLast).hasSize(1);
        assertMvpItem(singleLast.get(0), 5, f.player(0), f.spec(0), null, 10_000L, f.t1Id(), f.t1Name(), t1LogoUrl);

        List<Map<String, Object>> maxSize = assertPagedEnvelope(getMvp(null, f.auctionId(), 0, 100), 0, 100, 5);
        assertThat(maxSize).hasSize(5);

        List<Map<String, Object>> defaults = assertPagedEnvelope(getMvp(null, f.auctionId()), 0, 20, 5);
        assertThat(defaults).hasSize(5);
    }

    // ------------------------------------------------------------------ AC-8 & BR-4/BR-6: All-players paging

    @Test
    @Tag("AC-8")
    @Tag("BR-4")
    @Tag("BR-6")
    void playersPagingReturnsCreationOrderWithoutGapsOrRepeatsAndHonorsDefaults() {
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("Alpha" + letters(3), "One", "BATSMAN", null, null, null),
                new PlayerSpec("Beta" + letters(3), "Two", "BOWLER", null, null, null),
                new PlayerSpec("Gamma" + letters(3), "Three", "ALL_ROUNDER", null, null, null),
                new PlayerSpec("Delta" + letters(3), "Four", "WICKET_KEEPER", null, null, null),
                new PlayerSpec("Epsilon" + letters(3), "Five", "BATSMAN", null, null, null));

        ResultsFixture f = createDraftResultsFixture(specs);
        start(f.token(), f.auctionId()).then().statusCode(200);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        List<Long> collected = new ArrayList<>();
        List<Map<String, Object>> p0 = assertPagedEnvelope(getPlayersResult(null, f.auctionId(), 0, 2), 0, 2, 5);
        assertThat(p0).hasSize(2);
        p0.forEach(item -> collected.add(((Number) item.get("playerId")).longValue()));

        List<Map<String, Object>> p1 = assertPagedEnvelope(getPlayersResult(null, f.auctionId(), 1, 2), 1, 2, 5);
        assertThat(p1).hasSize(2);
        p1.forEach(item -> collected.add(((Number) item.get("playerId")).longValue()));

        List<Map<String, Object>> p2 = assertPagedEnvelope(getPlayersResult(null, f.auctionId(), 2, 2), 2, 2, 5);
        assertThat(p2).hasSize(1);
        p2.forEach(item -> collected.add(((Number) item.get("playerId")).longValue()));

        assertThat(collected).containsExactlyElementsOf(f.playerIds());

        // Past the end
        List<Map<String, Object>> p3 = assertPagedEnvelope(getPlayersResult(null, f.auctionId(), 3, 2), 3, 2, 5);
        assertThat(p3).isEmpty();

        // Default page=0, size=20
        List<Map<String, Object>> defaults = assertPagedEnvelope(getPlayersResult(null, f.auctionId()), 0, 20, 5);
        assertThat(defaults)
                .extracting(item -> ((Number) item.get("playerId")).longValue())
                .containsExactlyElementsOf(f.playerIds());

        // Valid size boundaries: size=1 and size=100
        assertThat(assertPagedEnvelope(getPlayersResult(null, f.auctionId(), 0, 1), 0, 1, 5)).hasSize(1);
        assertThat(assertPagedEnvelope(getPlayersResult(null, f.auctionId(), 0, 100), 0, 100, 5)).hasSize(5);
    }

    // ------------------------------------------------------------------ AC-9 & BR-6: paging validation

    @Test
    @Tag("AC-9")
    @Tag("BR-6")
    void invalidPagingParamsReturn400ValidationFailedNamingSizeOrPageOnBothEndpoints() {
        ResultsFixture f = createDraftResultsFixture(fourStandardPlayers());
        start(f.token(), f.auctionId()).then().statusCode(200);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        for (String path : List.of(mvpPath(f.auctionId()), playersResultPath(f.auctionId()))) {
            for (String badSize : List.of("0", "-1", "101", "x")) {
                given().queryParam("size", badSize)
                        .get(path)
                        .then()
                        .statusCode(400)
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("VALIDATION_FAILED"))
                        .body("requestId", notNullValue())
                        .body("fieldErrors[*].field", hasItem("size"));
            }

            for (String badPage : List.of("-1", "x")) {
                given().queryParam("page", badPage)
                        .get(path)
                        .then()
                        .statusCode(400)
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("VALIDATION_FAILED"))
                        .body("requestId", notNullValue())
                        .body("fieldErrors[*].field", hasItem("page"));
            }
        }
    }

    // ------------------------------------------------------------------ BR-8: check order precedence

    @Test
    @Tag("BR-8")
    void checkOrderIs401Before400Before404Before409OnBothEndpoints() {
        ResultsFixture draft = createDraftResultsFixture(fourStandardPlayers());
        ResultsFixture live = createDraftResultsFixture(fourStandardPlayers());
        start(live.token(), live.auctionId()).then().statusCode(200);

        String missingId = unknownAuctionId();

        for (String suffix : List.of("/results/mvp", "/results/players")) {
            String missingUrl = AUCTIONS + "/" + missingId + suffix;
            String draftUrl = AUCTIONS + "/" + draft.auctionId() + suffix;
            String liveUrl = AUCTIONS + "/" + live.auctionId() + suffix;

            // 1. 401 before 400, 404, and 409 (invalid token + invalid paging + unknown/DRAFT/LIVE auction)
            Response unauthOverBadPagingAndNotFound = given().header("Authorization", "Bearer abc.def.ghi")
                    .queryParam("size", 0)
                    .queryParam("page", -1)
                    .get(missingUrl);
            assertProblem(unauthOverBadPagingAndNotFound, 401, "UNAUTHENTICATED");

            Response unauthOverNotCompleted =
                    given().header("Authorization", "Bearer abc.def.ghi").get(draftUrl);
            assertProblem(unauthOverNotCompleted, 401, "UNAUTHENTICATED");

            // 2. 400 before 404 (valid/no token + invalid paging + unknown auction)
            given().queryParam("size", 0)
                    .get(missingUrl)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("size"));

            given().queryParam("page", -1)
                    .get(missingUrl)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("page"));

            // 3. 400 before 409 (valid/no token + invalid paging + DRAFT or LIVE auction)
            given().queryParam("size", 101)
                    .get(draftUrl)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("size"));

            given().queryParam("page", "x")
                    .get(liveUrl)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("page"));

            // 4. 404 before 409 (valid/no token + valid paging + unknown auction)
            assertProblem(given().get(missingUrl), 404, "AUCTION_NOT_FOUND");

            // 5. 409 (valid/no token + valid paging + existing DRAFT/LIVE auction)
            assertAuctionNotCompleted(given().get(draftUrl));
            assertAuctionNotCompleted(given().get(liveUrl));
        }
    }
}
