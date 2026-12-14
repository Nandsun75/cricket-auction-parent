package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeam;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.deleteTeam;
import static com.cricketauction.functional.TeamTestHelper.editTeamBody;
import static com.cricketauction.functional.TeamTestHelper.extractId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.putTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static com.cricketauction.functional.TeamTestHelper.teamPath;
import static com.cricketauction.functional.TeamTestHelper.teamsPath;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
 * FEAT-003 AC-6 (edit), AC-7 (rename), AC-10..AC-14, AC-16 (below cap), AC-17, AC-18 (writes) & BR-14:
 * editing teams, owner changes, optimistic locking and concurrent PUTs, deleting teams and cascade
 * deletion with DRAFT auction, non-owner and team-owner 403s, unknown auction/team ids, and check order.
 */
@Tag("FEAT-003")
class FEAT003EditAndDeleteFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-10 (edit keeping owner & optimistic locking)

    @Test
    @Tag("AC-10")
    void editKeepingOwnerUpdatesNameIncrementsVersionAndAdvancesUpdatedAt() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);

        Response created = createTeam(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long teamId = extractId(created);
        int v = created.path("version");
        Instant createdAt = Instant.parse(created.path("createdAt"));

        sleepMillis(50);

        Response edited = given().auth().oauth2(a.accessToken())
                .header("X-Request-Id", "ft-feat003-put-1")
                .contentType(ContentType.JSON)
                .body(editTeamBody("  Hyd Hawks  ", o1.phone(), v))
                .put(teamPath(auctionId, teamId));

        edited.then()
                .statusCode(200)
                .header("X-Request-Id", equalTo("ft-feat003-put-1"))
                .body("auctionId", equalTo(auctionId))
                .body("name", equalTo("Hyd Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(o1.phoneMasked()))
                .body("version", equalTo(v + 1))
                .body("createdAt", endsWith("Z"))
                .body("updatedAt", endsWith("Z"));

        assertThat(extractId(edited)).isEqualTo(teamId);
        Instant editedCreatedAt = Instant.parse(edited.path("createdAt"));
        Instant editedUpdatedAt = Instant.parse(edited.path("updatedAt"));
        assertThat(editedCreatedAt).isEqualTo(createdAt);
        assertThat(editedUpdatedAt).isAfter(createdAt);

        // Following GET returns the persisted state
        Response fetched = getTeam(a.accessToken(), auctionId, teamId);
        fetched.then()
                .statusCode(200)
                .body("name", equalTo("Hyd Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("owner.status", equalTo("PENDING"))
                .body("version", equalTo(v + 1));
        assertThat(Instant.parse(fetched.path("updatedAt"))).isEqualTo(editedUpdatedAt);
    }

    @Test
    @Tag("AC-10")
    void staleOrFutureVersionReturns409ConcurrentUpdateAndChangesNothing() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long teamId = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Advance to version 1
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("Hyd Hawks v1", o1.phone(), 0))
                .then()
                .statusCode(200)
                .body("version", equalTo(1));

        // Stale version v - 1 (= 0)
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("Stale Attempt", o1.phone(), 0))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("CONCURRENT_UPDATE"))
                .body("requestId", notNullValue());

        // Future version v + 1 (= 2)
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("Future Attempt", o1.phone(), 2))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("CONCURRENT_UPDATE"));

        // Team unchanged at version 1
        getTeam(a.accessToken(), auctionId, teamId)
                .then()
                .statusCode(200)
                .body("name", equalTo("Hyd Hawks v1"))
                .body("version", equalTo(1));
    }

    @Test
    @Tag("AC-10")
    void editValidationFailuresNameFailingFieldsAndLeaveTeamUnchanged() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long teamId = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Empty object -> names name, ownerPhone, version
        putTeam(a.accessToken(), auctionId, teamId, Map.of())
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", containsInAnyOrder("name", "ownerPhone", "version"));

        // Missing version
        putTeam(a.accessToken(), auctionId, teamId, teamBody("Hyd Hawks", o1.phone()))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        // Null version
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("Hyd Hawks", o1.phone(), null))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        // Negative version (BR-9: version >= 0)
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("Hyd Hawks", o1.phone(), -1))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("version"));

        // Missing ownerPhone
        putTeam(a.accessToken(), auctionId, teamId, Map.of("name", "Hyd Hawks", "version", 0))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        // Malformed ownerPhone on PUT
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("Hyd Hawks", "+919876543210", 0))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("ownerPhone"));

        // Blank and >50 char name on PUT
        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("   ", o1.phone(), 0))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        putTeam(a.accessToken(), auctionId, teamId, editTeamBody("a".repeat(51), o1.phone(), 0))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("name"));

        // Team completely unchanged
        getTeam(a.accessToken(), auctionId, teamId)
                .then()
                .statusCode(200)
                .body("name", equalTo("Hyderabad Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("version", equalTo(0));
    }

    @Test
    @Tag("AC-10")
    void twoConcurrentPutsWithSameVersionProduceExactlyOne200AndOne409() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 5; round++) {
                String auctionId = createDraftAuction(a);
                long teamId = createTeamId(a.accessToken(), auctionId, "Race Team " + round, o1.phone());

                Map<String, Object> editA = editTeamBody("Winner A " + round, o1.phone(), 0);
                Map<String, Object> editB = editTeamBody("Winner B " + round, o1.phone(), 0);

                CountDownLatch go = new CountDownLatch(1);
                Callable<Response> taskA = () -> {
                    go.await();
                    return putTeam(a.accessToken(), auctionId, teamId, editA);
                };
                Callable<Response> taskB = () -> {
                    go.await();
                    return putTeam(a.accessToken(), auctionId, teamId, editB);
                };
                Future<Response> fA = pool.submit(taskA);
                Future<Response> fB = pool.submit(taskB);
                go.countDown();

                List<Response> results = List.of(fA.get(), fB.get());
                List<Response> wins = results.stream().filter(r -> r.statusCode() == 200).toList();
                List<Response> conflicts = results.stream().filter(r -> r.statusCode() == 409).toList();

                assertThat(wins).as("round %d: exactly one 200", round).hasSize(1);
                assertThat(conflicts).as("round %d: exactly one 409", round).hasSize(1);
                conflicts.get(0).then()
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("CONCURRENT_UPDATE"))
                        .body("requestId", notNullValue());

                String winningName = wins.get(0).path("name");
                wins.get(0).then().body("version", equalTo(1));
                getTeam(a.accessToken(), auctionId, teamId)
                        .then()
                        .statusCode(200)
                        .body("name", equalTo(winningName))
                        .body("version", equalTo(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ AC-11, AC-5 & AC-6 (owner change on edit)

    @Test
    @Tag("AC-11")
    @Tag("AC-5")
    @Tag("AC-6")
    void editCanChangeOwnerResetsPendingFreesOldOwnerAndRejectsInvalidOwners() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        TestUser o3 = registerUserAccount("Kiran", "Das");
        String auctionId = createDraftAuction(a);

        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());

        // AC-6: editing T2 to O1 (who already owns T1) -> 409 OWNER_ALREADY_HAS_TEAM, T2 unchanged
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("Mumbai Kings", o1.phone(), 0))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OWNER_ALREADY_HAS_TEAM"))
                .body("requestId", notNullValue());
        getTeam(a.accessToken(), auctionId, t2)
                .then()
                .statusCode(200)
                .body("owner.name", equalTo("Suresh"))
                .body("version", equalTo(0));

        // AC-5: editing T1 to auctioneer A -> 409 AUCTIONEER_CANNOT_OWN_TEAM, T1 unchanged
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad Hawks", a.phone(), 0))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTIONEER_CANNOT_OWN_TEAM"));

        // AC-11: editing T1 to unregistered phone U -> 404 OWNER_NOT_REGISTERED, T1 keeps O1
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad Hawks", freshPhone(), 0))
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OWNER_NOT_REGISTERED"))
                .body("requestId", notNullValue());
        getTeam(a.accessToken(), auctionId, t1)
                .then()
                .statusCode(200)
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("version", equalTo(0));

        // AC-11: changing T1's owner from O1 to O3 -> 200, owner = Kiran Das, status = PENDING, version = 1
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad Hawks", o3.phone(), 0))
                .then()
                .statusCode(200)
                .body("owner.name", equalTo("Kiran Das"))
                .body("owner.status", equalTo("PENDING"))
                .body("owner.phoneMasked", equalTo(o3.phoneMasked()))
                .body("version", equalTo(1));

        // Visibility updates immediately: O1 no longer sees phoneMasked on T1, O3 does
        getTeam(o1.accessToken(), auctionId, t1)
                .then()
                .statusCode(200)
                .body("owner", not(hasKey("phoneMasked")));
        getTeam(o3.accessToken(), auctionId, t1)
                .then()
                .statusCode(200)
                .body("owner.phoneMasked", equalTo(o3.phoneMasked()));

        // O1 is now freed and can own a new team in the same auction
        postTeam(a.accessToken(), auctionId, teamBody("Delhi Capitals", o1.phone()))
                .then()
                .statusCode(201)
                .body("owner.name", equalTo("Ravi Kumar"));
    }

    // ------------------------------------------------------------------ AC-7 (rename rules on edit)

    @Test
    @Tag("AC-7")
    void editRejectsCaseInsensitiveDuplicateNameAndAllowsSelfCaseRenameAndTrim() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String auctionId = createDraftAuction(a);

        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());

        // Renaming T2 to T1's name in uppercase -> 409 TEAM_NAME_TAKEN, T2 unchanged
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("HYDERABAD HAWKS", o2.phone(), 0))
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NAME_TAKEN"))
                .body("requestId", notNullValue());

        // Renaming T2 to T1's name with surrounding spaces -> 409 TEAM_NAME_TAKEN
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("  hyderabad hawks  ", o2.phone(), 0))
                .then()
                .statusCode(409)
                .body("errorCode", equalTo("TEAM_NAME_TAKEN"));

        getTeam(a.accessToken(), auctionId, t2)
                .then()
                .statusCode(200)
                .body("name", equalTo("Mumbai Kings"))
                .body("version", equalTo(0));

        // Renaming T1 to its own name in another case -> 200
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Hyderabad HAWKS", o1.phone(), 0))
                .then()
                .statusCode(200)
                .body("name", equalTo("Hyderabad HAWKS"))
                .body("version", equalTo(1));

        // 50 characters padded with spaces on PUT -> 200 stored trimmed
        String max50 = "Z".repeat(50);
        putTeam(a.accessToken(), auctionId, t1, editTeamBody(" " + max50 + " ", o1.phone(), 1))
                .then()
                .statusCode(200)
                .body("name", equalTo(max50))
                .body("version", equalTo(2));
    }

    // ------------------------------------------------------------------ AC-12 (delete)

    @Test
    @Tag("AC-12")
    void ownerDeletesTeamSubsequentGetDeletePutReturn404AndOwnerIsFreed() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        given().auth().oauth2(a.accessToken())
                .header("X-Request-Id", "ft-feat003-del-1")
                .delete(teamPath(auctionId, t1))
                .then()
                .statusCode(204)
                .header("X-Request-Id", equalTo("ft-feat003-del-1"))
                .body(emptyOrNullString());

        // Subsequent GET -> 404 TEAM_NOT_FOUND
        getTeam(auctionId, t1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NOT_FOUND"))
                .body("requestId", notNullValue());

        // List is now empty
        listTeams(auctionId).then().statusCode(200).body("$", empty());

        // Second DELETE -> 404 TEAM_NOT_FOUND
        deleteTeam(a.accessToken(), auctionId, t1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NOT_FOUND"));

        // PUT after DELETE -> 404 TEAM_NOT_FOUND
        putTeam(a.accessToken(), auctionId, t1, editTeamBody("Ghost Team", o1.phone(), 0))
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("TEAM_NOT_FOUND"));

        // O1 can now own a new team in the same auction -> 201
        postTeam(a.accessToken(), auctionId, teamBody("Bengaluru Blasters", o1.phone()))
                .then()
                .statusCode(201)
                .body("owner.name", equalTo("Ravi Kumar"));
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void twoConcurrentDeletesProduceOne204AndOne404() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Callable<Response> task = () -> {
                go.await();
                return deleteTeam(a.accessToken(), auctionId, t1);
            };
            Future<Response> f1 = pool.submit(task);
            Future<Response> f2 = pool.submit(task);
            go.countDown();

            List<Integer> statuses = List.of(f1.get().statusCode(), f2.get().statusCode());
            assertThat(statuses).containsExactlyInAnyOrder(204, 404);
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ AC-13 (writes by B or team owner O1 -> 403)

    @Test
    @Tag("AC-13")
    void nonAuctionOwnerAndTeamOwnerReceive403NotAuctionOwnerOnAllWritesAndNothingChanges() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        for (TestUser actor : List.of(b, o1)) {
            postTeam(actor.accessToken(), auctionId, teamBody("Unauthorized Add", o2.phone()))
                    .then()
                    .statusCode(403)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                    .body("requestId", notNullValue());

            putTeam(actor.accessToken(), auctionId, t1, editTeamBody("Hijacked Name", o1.phone(), 0))
                    .then()
                    .statusCode(403)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                    .body("requestId", notNullValue());

            deleteTeam(actor.accessToken(), auctionId, t1)
                    .then()
                    .statusCode(403)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("NOT_AUCTION_OWNER"))
                    .body("requestId", notNullValue());
        }

        // Team list and T1 remain completely unchanged
        listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", hasSize(1));
        getTeam(a.accessToken(), auctionId, t1)
                .then()
                .statusCode(200)
                .body("name", equalTo("Hyderabad Hawks"))
                .body("owner.name", equalTo("Ravi Kumar"))
                .body("version", equalTo(0));
    }

    // ------------------------------------------------------------------ AC-14 (unknown auction on writes)

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"ZZZZZZZZZZZZ", "1"})
    void unknownAuctionIdReturns404AuctionNotFoundOnAllWriteEndpoints(String unknownAuctionId) {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");

        for (TestUser caller : List.of(a, b)) {
            postTeam(caller.accessToken(), unknownAuctionId, teamBody("Hyderabad Hawks", o1.phone()))
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("AUCTION_NOT_FOUND"))
                    .body("requestId", notNullValue());

            putTeam(caller.accessToken(), unknownAuctionId, 1, editTeamBody("Hyderabad Hawks", o1.phone(), 0))
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("AUCTION_NOT_FOUND"));

            deleteTeam(caller.accessToken(), unknownAuctionId, 1)
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
        }
    }

    // ------------------------------------------------------------------ BR-3 (bad/foreign teamId on PUT & DELETE)

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void invalidUnknownOrForeignTeamIdReturns404TeamNotFoundOnPutAndDelete() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auction1 = createDraftAuction(a);
        String auction2 = createDraftAuction(a);
        long foreignTeamId = createTeamId(a.accessToken(), auction1, "Foreign Hawks", o1.phone());

        for (Object badTeamId : List.of(foreignTeamId, 999_999_999L, 0, -1, "abc")) {
            putTeam(a.accessToken(), auction2, badTeamId, editTeamBody("Renamed", o1.phone(), 0))
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("TEAM_NOT_FOUND"));

            deleteTeam(a.accessToken(), auction2, badTeamId)
                    .then()
                    .statusCode(404)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("TEAM_NOT_FOUND"));
        }
    }

    // ------------------------------------------------------------------ AC-17 (cascade delete with DRAFT auction)

    @Test
    @Tag("AC-17")
    void deletingDraftAuctionRemovesItsTeamsAndTeamEndpointsReturn404AuctionNotFound() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String auctionId = createDraftAuction(a);

        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());
        listTeams(auctionId).then().statusCode(200).body("$", hasSize(2));

        deleteAuction(a.accessToken(), auctionId).then().statusCode(204);

        listTeams(auctionId)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"))
                .body("requestId", notNullValue());

        getTeam(auctionId, t1)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("AUCTION_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ AC-18 (writes auth)

    @Test
    @Tag("AC-18")
    void unauthenticatedOrBadTokenOnPostPutDeleteReturns401Unauthenticated() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createDraftAuction(a);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // No token
        given().contentType(ContentType.JSON).body(teamBody("No Auth", o1.phone())).post(teamsPath(auctionId))
                .then().statusCode(401).contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED")).body("requestId", notNullValue());

        given().contentType(ContentType.JSON).body(editTeamBody("No Auth", o1.phone(), 0)).put(teamPath(auctionId, t1))
                .then().statusCode(401).contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        given().delete(teamPath(auctionId, t1))
                .then().statusCode(401).contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // Malformed token
        given().header("Authorization", "Bearer abc.def.ghi")
                .contentType(ContentType.JSON).body(teamBody("Bad Auth", o1.phone())).post(teamsPath(auctionId))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        given().header("Authorization", "Bearer abc.def.ghi")
                .contentType(ContentType.JSON).body(editTeamBody("Bad Auth", o1.phone(), 0)).put(teamPath(auctionId, t1))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        given().header("Authorization", "Bearer abc.def.ghi")
                .delete(teamPath(auctionId, t1))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    // ------------------------------------------------------------------ AC-16 & BR-14 (check order below cap)

    @Test
    @Tag("AC-16")
    void postCheckOrderBelowCapFollowsBr14() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String unregistered = freshPhone();
        String auctionId = createDraftAuction(a);

        createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());

        // 401 before 415 / 400 / 404
        given().contentType("text/plain").body("{ broken").post(teamsPath("ZZZZZZZZZZZZ"))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        // 415 before 400 / 404
        given().auth().oauth2(a.accessToken()).contentType("text/plain").body("{ broken").post(teamsPath("ZZZZZZZZZZZZ"))
                .then().statusCode(415).body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));

        // 400 VALIDATION_FAILED before 404 AUCTION_NOT_FOUND and 403 NOT_AUCTION_OWNER
        postTeam(a.accessToken(), "ZZZZZZZZZZZZ", teamBody("", "bad"))
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));
        postTeam(b.accessToken(), auctionId, teamBody("", "bad"))
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));

        // 404 AUCTION_NOT_FOUND before 403 NOT_AUCTION_OWNER
        postTeam(b.accessToken(), "ZZZZZZZZZZZZ", teamBody("Hyderabad Hawks", unregistered))
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // 403 NOT_AUCTION_OWNER before 404 OWNER_NOT_REGISTERED and 409 conflicts
        postTeam(b.accessToken(), auctionId, teamBody("Hyderabad Hawks", unregistered))
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // AC-16: 404 OWNER_NOT_REGISTERED before 409 TEAM_NAME_TAKEN
        postTeam(a.accessToken(), auctionId, teamBody("Hyderabad Hawks", unregistered))
                .then().statusCode(404).body("errorCode", equalTo("OWNER_NOT_REGISTERED"));

        // AC-16: 409 AUCTIONEER_CANNOT_OWN_TEAM before 409 TEAM_NAME_TAKEN
        postTeam(a.accessToken(), auctionId, teamBody("Hyderabad Hawks", a.phone()))
                .then().statusCode(409).body("errorCode", equalTo("AUCTIONEER_CANNOT_OWN_TEAM"));

        // AC-16: 409 OWNER_ALREADY_HAS_TEAM before 409 TEAM_NAME_TAKEN
        postTeam(a.accessToken(), auctionId, teamBody("Hyderabad Hawks", o1.phone()))
                .then().statusCode(409).body("errorCode", equalTo("OWNER_ALREADY_HAS_TEAM"));
    }

    @Test
    @Tag("AC-16")
    @Tag("EDGE")
    void putAndDeleteCheckOrdersFollowBr14() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);
        String unregistered = freshPhone();
        String auctionId = createDraftAuction(a);

        createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());
        long t2 = createTeamId(a.accessToken(), auctionId, "Mumbai Kings", o2.phone());

        // PUT: 401 before 415/400/404
        given().contentType("text/plain").body("{ broken").put(teamPath("ZZZZZZZZZZZZ", 999))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        // PUT: 415 before 400/404
        given().auth().oauth2(a.accessToken()).contentType("text/plain").body("{ broken").put(teamPath("ZZZZZZZZZZZZ", 999))
                .then().statusCode(415).body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));

        // PUT: 400 before 404 AUCTION_NOT_FOUND and 403 NOT_AUCTION_OWNER
        putTeam(a.accessToken(), "ZZZZZZZZZZZZ", 999, editTeamBody("", "bad", -1))
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));
        putTeam(b.accessToken(), auctionId, t2, editTeamBody("", "bad", -1))
                .then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));

        // PUT: 404 AUCTION_NOT_FOUND before 403 NOT_AUCTION_OWNER
        putTeam(b.accessToken(), "ZZZZZZZZZZZZ", 999, editTeamBody("New Name", unregistered, 99))
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // PUT: 403 NOT_AUCTION_OWNER before 404 TEAM_NOT_FOUND
        putTeam(b.accessToken(), auctionId, 999_999_999, editTeamBody("New Name", unregistered, 99))
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));

        // PUT: 404 TEAM_NOT_FOUND before 409 CONCURRENT_UPDATE
        putTeam(a.accessToken(), auctionId, 999_999_999, editTeamBody("Hyderabad Hawks", unregistered, 99))
                .then().statusCode(404).body("errorCode", equalTo("TEAM_NOT_FOUND"));

        // PUT: 409 CONCURRENT_UPDATE before 404 OWNER_NOT_REGISTERED and 409 owner/name checks
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("Hyderabad Hawks", unregistered, 99))
                .then().statusCode(409).body("errorCode", equalTo("CONCURRENT_UPDATE"));

        // PUT: 404 OWNER_NOT_REGISTERED before 409 TEAM_NAME_TAKEN
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("Hyderabad Hawks", unregistered, 0))
                .then().statusCode(404).body("errorCode", equalTo("OWNER_NOT_REGISTERED"));

        // PUT: 409 AUCTIONEER_CANNOT_OWN_TEAM before 409 TEAM_NAME_TAKEN
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("Hyderabad Hawks", a.phone(), 0))
                .then().statusCode(409).body("errorCode", equalTo("AUCTIONEER_CANNOT_OWN_TEAM"));

        // PUT: 409 OWNER_ALREADY_HAS_TEAM before 409 TEAM_NAME_TAKEN
        putTeam(a.accessToken(), auctionId, t2, editTeamBody("Hyderabad Hawks", o1.phone(), 0))
                .then().statusCode(409).body("errorCode", equalTo("OWNER_ALREADY_HAS_TEAM"));

        // DELETE: 401 before 404 AUCTION_NOT_FOUND
        given().delete(teamPath("ZZZZZZZZZZZZ", 999))
                .then().statusCode(401).body("errorCode", equalTo("UNAUTHENTICATED"));

        // DELETE: 404 AUCTION_NOT_FOUND before 403 NOT_AUCTION_OWNER
        deleteTeam(b.accessToken(), "ZZZZZZZZZZZZ", 999)
                .then().statusCode(404).body("errorCode", equalTo("AUCTION_NOT_FOUND"));

        // DELETE: 403 NOT_AUCTION_OWNER before 404 TEAM_NOT_FOUND
        deleteTeam(b.accessToken(), auctionId, 999_999_999)
                .then().statusCode(403).body("errorCode", equalTo("NOT_AUCTION_OWNER"));
    }
}
