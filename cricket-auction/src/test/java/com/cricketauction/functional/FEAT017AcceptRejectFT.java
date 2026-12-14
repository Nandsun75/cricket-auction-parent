package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.acceptPath;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-017 AC-1 to AC-5 (BR-1, BR-2, BR-4 to BR-7): a team owner accepts or rejects the invitation, only that
 * team's owner may answer, not-found and token checks in the BR-7 order, status across team edits, and the
 * guarded update against a concurrent owner change or team removal.
 */
@Tag("FEAT-017")
class FEAT017AcceptRejectFT extends FunctionalTestBase {

    /** A's DRAFT auction a1 (m = 4, M = 5) with T1 owned by O1 and T2 owned by O2, both PENDING. */
    private record Fixture(TestUser a, TestUser o1, TestUser o2, TestUser o3, TestUser b, String a1, long t1, long t2) {}

    private static Fixture fixture() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", "Reddy");
        TestUser o3 = registerUserAccount("Kiran", "Das");
        TestUser b = registerUserAccount("Bala", "Murthy");
        String a1 = createAuction(a, 4, 5);
        long t1 = createTeamId(a.accessToken(), a1, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), a1, "Chennai Chargers", o2.phone());
        return new Fixture(a, o1, o2, o3, b, a1, t1, t2);
    }

    private static void assertProblem(Response response, int status, String errorCode) {
        response.then()
                .statusCode(status)
                .contentType("application/problem+json")
                .body("errorCode", equalTo(errorCode))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void ownerAcceptsAndASecondAcceptIsIdempotent() {
        Fixture f = fixture();

        Response accepted = accept(f.o1().accessToken(), f.a1(), f.t1());
        accepted.then()
                .statusCode(200)
                .body("auctionId", equalTo(f.a1()))
                .body("name", equalTo("Hyderabad Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("ACCEPTED"))
                .body("owner.phoneMasked", equalTo(f.o1().phoneMasked()))
                .body("version", equalTo(1));
        assertThat(((Number) accepted.path("id")).longValue()).isEqualTo(f.t1());

        // Public GET (no token): owner = { name, status: ACCEPTED }, no phone
        getTeam(f.a1(), f.t1())
                .then()
                .statusCode(200)
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("ACCEPTED"))
                .body("owner", not(hasKey("phoneMasked")))
                .body("version", equalTo(1));

        // Second accept -> 200 with the same version
        accept(f.o1().accessToken(), f.a1(), f.t1())
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("ACCEPTED"))
                .body("owner.phoneMasked", equalTo(f.o1().phoneMasked()))
                .body("version", equalTo(1));

        // T2 untouched
        getTeam(f.a1(), f.t2()).then().statusCode(200).body("owner.status", equalTo("PENDING")).body("version", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    void ownerRejectsRepeatsAndSwitchesBothWays() {
        Fixture f = fixture();
        String o2 = f.o2().accessToken();

        reject(o2, f.a1(), f.t2())
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("REJECTED"))
                .body("owner.phoneMasked", equalTo(f.o2().phoneMasked()))
                .body("version", equalTo(1));
        listTeams(f.a1()).then().statusCode(200).body("$[*].owner.status", contains("PENDING", "REJECTED"));

        reject(o2, f.a1(), f.t2()).then().statusCode(200).body("owner.status", equalTo("REJECTED")).body("version", equalTo(1));
        listTeams(f.a1()).then().statusCode(200).body("$[*].name", contains("Hyderabad Hawks", "Chennai Chargers"));

        accept(o2, f.a1(), f.t2()).then().statusCode(200).body("owner.status", equalTo("ACCEPTED")).body("version", equalTo(2));
        listTeams(f.a1()).then().statusCode(200).body("$[*].owner.status", contains("PENDING", "ACCEPTED"));

        reject(o2, f.a1(), f.t2()).then().statusCode(200).body("owner.status", equalTo("REJECTED")).body("version", equalTo(3));
        listTeams(f.a1()).then().statusCode(200).body("$[*].owner.status", contains("PENDING", "REJECTED"));
    }

    // ------------------------------------------------------------------ AC-3

    @Test
    @Tag("AC-3")
    void onlyTheTeamsOwnerMayAnswer() {
        Fixture f = fixture();

        for (TestUser other : List.of(f.a(), f.o2(), f.b())) {
            assertProblem(accept(other.accessToken(), f.a1(), f.t1()), 403, "NOT_TEAM_OWNER");
            assertProblem(reject(other.accessToken(), f.a1(), f.t1()), 403, "NOT_TEAM_OWNER");
        }
        getTeam(f.a1(), f.t1()).then().statusCode(200).body("owner.status", equalTo("PENDING")).body("version", equalTo(0));

        // Same after O1 accepted: nobody else can flip it
        accept(f.o1().accessToken(), f.a1(), f.t1()).then().statusCode(200);
        for (TestUser other : List.of(f.a(), f.o2(), f.b())) {
            assertProblem(reject(other.accessToken(), f.a1(), f.t1()), 403, "NOT_TEAM_OWNER");
        }
        getTeam(f.a1(), f.t1()).then().statusCode(200).body("owner.status", equalTo("ACCEPTED")).body("version", equalTo(1));
    }

    // ------------------------------------------------------------------ AC-4

    @Test
    @Tag("AC-4")
    void unknownAuctionReturns404AuctionNotFound() {
        Fixture f = fixture();
        for (String auctionId : List.of(unknownAuctionId(), "1")) {
            assertProblem(accept(f.o1().accessToken(), auctionId, f.t1()), 404, "AUCTION_NOT_FOUND");
            assertProblem(reject(f.o1().accessToken(), auctionId, f.t1()), 404, "AUCTION_NOT_FOUND");
            // B (not an owner) on an unknown auction: 404 before 403
            assertProblem(accept(f.b().accessToken(), auctionId, 99999), 404, "AUCTION_NOT_FOUND");
        }
        getTeam(f.a1(), f.t1()).then().body("owner.status", equalTo("PENDING"));
    }

    @ParameterizedTest
    @Tag("AC-4")
    @ValueSource(strings = {"99999", "abc", "0", "-1", "1.5", "99999999999999999999"})
    void unknownOrMalformedTeamIdReturns404TeamNotFound(String teamId) {
        Fixture f = fixture();
        assertProblem(accept(f.o1().accessToken(), f.a1(), teamId), 404, "TEAM_NOT_FOUND");
        assertProblem(reject(f.o1().accessToken(), f.a1(), teamId), 404, "TEAM_NOT_FOUND");
        // B on an unknown team -> 404, not 403
        assertProblem(accept(f.b().accessToken(), f.a1(), teamId), 404, "TEAM_NOT_FOUND");
    }

    @Test
    @Tag("AC-4")
    void teamOfAnotherAuctionReturns404TeamNotFoundEvenForItsOwner() {
        Fixture f = fixture();
        String other = createAuction(f.a(), 4, 5, 2);
        long t3 = createTeamId(f.a().accessToken(), other, "Delhi Daredevils", f.o3().phone());

        assertProblem(accept(f.o3().accessToken(), f.a1(), t3), 404, "TEAM_NOT_FOUND");
        assertProblem(reject(f.o3().accessToken(), f.a1(), t3), 404, "TEAM_NOT_FOUND");
        assertProblem(accept(f.o1().accessToken(), other, f.t1()), 404, "TEAM_NOT_FOUND");
        getTeam(other, t3).then().statusCode(200).body("owner.status", equalTo("PENDING"));
        getTeam(f.a1(), f.t1()).then().statusCode(200).body("owner.status", equalTo("PENDING"));
    }

    @Test
    @Tag("AC-4")
    void missingOrInvalidTokenReturns401BeforeAnyOtherCheck() throws Exception {
        Fixture f = fixture();
        long now = System.currentTimeMillis() / 1000;
        String iss = jwtPayload(f.o1().accessToken()).str("iss");
        String sub = jwtPayload(f.o1().accessToken()).str("sub");
        String wrongKey = signedJwt("some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + sub + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss
                        + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        String forgedSub = signedJwt("some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + randomForgedSub() + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + iss
                        + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");

        for (String path : List.of(acceptPath(f.a1(), f.t1()), acceptPath(f.a1(), f.t1()).replace("/accept", "/reject"),
                acceptPath(unknownAuctionId(), 99999), acceptPath(f.a1(), "abc"))) {
            assertProblem(given().post(path), 401, "UNAUTHENTICATED");
            assertProblem(given().header("Authorization", "Bearer abc.def.ghi").post(path), 401, "UNAUTHENTICATED");
            assertProblem(given().auth().oauth2(wrongKey).post(path), 401, "UNAUTHENTICATED");
            assertProblem(given().auth().oauth2(forgedSub).post(path), 401, "UNAUTHENTICATED");
        }
        getTeam(f.a1(), f.t1()).then().statusCode(200).body("owner.status", equalTo("PENDING")).body("version", equalTo(0));
    }

    @Test
    @Tag("AC-4")
    void jsonBodyOnAcceptIsIgnored() {
        Fixture f = fixture();
        given().auth().oauth2(f.o1().accessToken())
                .contentType(ContentType.JSON)
                .body("{ \"status\": \"REJECTED\" }")
                .post(acceptPath(f.a1(), f.t1()))
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("ACCEPTED"))
                .body("version", equalTo(1));
    }

    @Test
    @Tag("EDGE")
    void otherBodiesAndContentTypesAreIgnored() {
        Fixture f = fixture();
        String rejectPath = acceptPath(f.a1(), f.t2()).replace("/accept", "/reject");
        given().auth().oauth2(f.o2().accessToken())
                .contentType(ContentType.TEXT)
                .body("ACCEPTED")
                .post(rejectPath)
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("REJECTED"));
        given().auth().oauth2(f.o2().accessToken())
                .contentType(ContentType.JSON)
                .body("{ not json")
                .post(acceptPath(f.a1(), f.t2()))
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("ACCEPTED"));
        given().auth().oauth2(f.o1().accessToken())
                .contentType("application/xml")
                .body("<status>REJECTED</status>")
                .post(acceptPath(f.a1(), f.t1()))
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("ACCEPTED"));
    }

    // ------------------------------------------------------------------ AC-5

    @Test
    @Tag("AC-5")
    void editsKeepTheAnswerAndAnOwnerChangeResetsToPending() {
        Fixture f = fixture();
        String token = f.a().accessToken();

        accept(f.o1().accessToken(), f.a1(), f.t1()).then().statusCode(200);
        putTeam(token, f.a1(), f.t1(), editTeamBody("Hyderabad Hawks XI", f.o1().phone(), 1))
                .then()
                .statusCode(200)
                .body("name", equalTo("Hyderabad Hawks XI"))
                .body("owner.status", equalTo("ACCEPTED"))
                .body("version", equalTo(2));
        getTeam(f.a1(), f.t1()).then().body("owner.status", equalTo("ACCEPTED"));

        reject(f.o2().accessToken(), f.a1(), f.t2()).then().statusCode(200);
        putTeam(token, f.a1(), f.t2(), editTeamBody("Chennai Chargers XI", f.o2().phone(), 1))
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("REJECTED"))
                .body("version", equalTo(2));

        putTeam(token, f.a1(), f.t2(), editTeamBody("Chennai Chargers XI", f.o3().phone(), 2))
                .then()
                .statusCode(200)
                .body("owner.name", equalTo("Kiran Das"))
                .body("owner.status", equalTo("PENDING"))
                .body("version", equalTo(3));

        assertProblem(accept(f.o2().accessToken(), f.a1(), f.t2()), 403, "NOT_TEAM_OWNER");
        assertProblem(reject(f.o2().accessToken(), f.a1(), f.t2()), 403, "NOT_TEAM_OWNER");
        getTeam(f.a1(), f.t2()).then().body("owner.status", equalTo("PENDING")).body("version", equalTo(3));

        accept(f.o3().accessToken(), f.a1(), f.t2())
                .then()
                .statusCode(200)
                .body("owner.name", equalTo("Kiran Das"))
                .body("owner.status", equalTo("ACCEPTED"))
                .body("owner.phoneMasked", equalTo(f.o3().phoneMasked()))
                .body("version", equalTo(4));
    }

    @Test
    @Tag("EDGE")
    void ownerChangedAwayAndBackStartsAgainFromPending() {
        Fixture f = fixture();
        String token = f.a().accessToken();
        accept(f.o1().accessToken(), f.a1(), f.t1()).then().statusCode(200);
        putTeam(token, f.a1(), f.t1(), editTeamBody("Hyderabad Hawks", f.o3().phone(), 1)).then().statusCode(200);
        putTeam(token, f.a1(), f.t1(), editTeamBody("Hyderabad Hawks", f.o1().phone(), 2))
                .then()
                .statusCode(200)
                .body("owner.status", equalTo("PENDING"));
        accept(f.o1().accessToken(), f.a1(), f.t1()).then().statusCode(200).body("owner.status", equalTo("ACCEPTED"));
    }

    @Test
    @Tag("EDGE")
    void deletedTeamReturns404TeamNotFoundToItsFormerOwner() {
        Fixture f = fixture();
        deleteTeam(f.a().accessToken(), f.a1(), f.t1()).then().statusCode(204);
        assertProblem(accept(f.o1().accessToken(), f.a1(), f.t1()), 404, "TEAM_NOT_FOUND");
        assertProblem(reject(f.o1().accessToken(), f.a1(), f.t1()), 404, "TEAM_NOT_FOUND");
    }

    // ------------------------------------------------------------------ concurrency (Design note, BR-4)

    @Test
    @Tag("EDGE")
    void concurrentSameAnswerAcceptsAllSucceedAndBumpVersionOnce() throws Exception {
        Fixture f = fixture();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return accept(f.o1().accessToken(), f.a1(), f.t1());
                }));
            }
            go.countDown();
            for (Future<Response> future : futures) {
                future.get().then().statusCode(200).body("owner.status", equalTo("ACCEPTED")).body("version", equalTo(1));
            }
        } finally {
            pool.shutdownNow();
        }
        getTeam(f.a1(), f.t1()).then().body("owner.status", equalTo("ACCEPTED")).body("version", equalTo(1));
    }

    @Test
    @Tag("EDGE")
    void oldOwnersAcceptRacingAnOwnerChangeNeverOverwritesTheNewOwnersPending() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o3 = registerUserAccount("Kiran", "Das");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createAuction(a, 4, 5);
                long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
                CountDownLatch go = new CountDownLatch(1);
                Callable<Response> acceptCall = () -> {
                    go.await();
                    return accept(o1.accessToken(), auctionId, t1);
                };
                Callable<Response> changeCall = () -> {
                    go.await();
                    return putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad Hawks", o3.phone(), 0));
                };
                Future<Response> acceptFuture = pool.submit(acceptCall);
                Future<Response> changeFuture = pool.submit(changeCall);
                go.countDown();
                Response accepted = acceptFuture.get();
                Response changed = changeFuture.get();
                Response finalTeam = getTeam(auctionId, t1);
                finalTeam.then().statusCode(200);
                String finalOwner = finalTeam.path("owner.name");
                String finalStatus = finalTeam.path("owner.status");

                if (changed.statusCode() == 200) {
                    assertThat(accepted.statusCode()).as("round %d: accept after owner change", round).isEqualTo(403);
                    accepted.then().body("errorCode", equalTo("NOT_TEAM_OWNER"));
                    assertThat(finalOwner).as("round %d", round).isEqualTo("Kiran Das");
                    assertThat(finalStatus).as("round %d: new owner stays PENDING", round).isEqualTo("PENDING");
                } else {
                    assertThat(changed.statusCode()).as("round %d: PUT lost to accept", round).isEqualTo(409);
                    changed.then().body("errorCode", equalTo("CONCURRENT_UPDATE"));
                    assertThat(accepted.statusCode()).as("round %d", round).isEqualTo(200);
                    assertThat(finalOwner).as("round %d", round).isEqualTo("Ravi Kumar");
                    assertThat(finalStatus).as("round %d", round).isEqualTo("ACCEPTED");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Tag("EDGE")
    void acceptRacingATeamDeleteEndsWithTheTeamGone() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createAuction(a, 4, 5);
                long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
                CountDownLatch go = new CountDownLatch(1);
                Future<Response> acceptFuture = pool.submit(() -> {
                    go.await();
                    return accept(o1.accessToken(), auctionId, t1);
                });
                Future<Response> deleteFuture = pool.submit(() -> {
                    go.await();
                    return deleteTeam(a.accessToken(), auctionId, t1);
                });
                go.countDown();
                Response accepted = acceptFuture.get();
                Response deleted = deleteFuture.get();
                assertThat(deleted.statusCode()).as("round %d: delete", round).isEqualTo(204);
                assertThat(accepted.statusCode()).as("round %d: accept", round).isIn(200, 404);
                if (accepted.statusCode() == 404) {
                    accepted.then().body("errorCode", equalTo("TEAM_NOT_FOUND"));
                }
                getTeam(auctionId, t1).then().statusCode(404).body("errorCode", equalTo("TEAM_NOT_FOUND"));
                listTeams(auctionId).then().statusCode(200).body("$[*].id", not(hasItem((int) t1)));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
