package com.cricketauction.functional;

import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.listTeams;
import static com.cricketauction.functional.TeamTestHelper.postTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static com.cricketauction.functional.TeamTestHelper.teamBody;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-003 AC-21 & AC-22: concurrent team adds with the same name (different owners) or the same
 * owner (different names), repeated 10 times on fresh auctions reusing A's single access token.
 */
@Tag("FEAT-003")
class FEAT003ConcurrencyFT extends FunctionalTestBase {

    @Test
    @Tag("AC-21")
    void concurrentAddsWithSameNameProduceExactlyOne201AndOne409TeamNameTaken() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createDraftAuction(a);
                CountDownLatch go = new CountDownLatch(1);

                Callable<Response> add1 = () -> {
                    go.await();
                    return postTeam(a.accessToken(), auctionId, teamBody("Pune Panthers", o1.phone()));
                };
                Callable<Response> add2 = () -> {
                    go.await();
                    return postTeam(a.accessToken(), auctionId, teamBody("Pune Panthers", o2.phone()));
                };

                Future<Response> f1 = pool.submit(add1);
                Future<Response> f2 = pool.submit(add2);
                go.countDown();

                List<Response> results = List.of(f1.get(), f2.get());
                List<Response> created = results.stream().filter(r -> r.statusCode() == 201).toList();
                List<Response> conflicts = results.stream().filter(r -> r.statusCode() == 409).toList();

                assertThat(created).as("round %d: exactly one 201", round).hasSize(1);
                assertThat(conflicts).as("round %d: exactly one 409", round).hasSize(1);
                conflicts.get(0).then()
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("TEAM_NAME_TAKEN"))
                        .body("requestId", notNullValue());

                listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", hasSize(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Tag("AC-21")
    @Tag("EDGE")
    void concurrentAddsWithCaseAndSpaceVariantNamesProduceExactlyOne201AndOne409TeamNameTaken() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        TestUser o2 = registerUserAccount("Suresh", null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 5; round++) {
                String auctionId = createDraftAuction(a);
                CountDownLatch go = new CountDownLatch(1);

                Future<Response> f1 = pool.submit(() -> {
                    go.await();
                    return postTeam(a.accessToken(), auctionId, teamBody("Pune Panthers", o1.phone()));
                });
                Future<Response> f2 = pool.submit(() -> {
                    go.await();
                    return postTeam(a.accessToken(), auctionId, teamBody("  pune panthers  ", o2.phone()));
                });
                go.countDown();

                List<Response> results = List.of(f1.get(), f2.get());
                List<Response> created = results.stream().filter(r -> r.statusCode() == 201).toList();
                List<Response> conflicts = results.stream().filter(r -> r.statusCode() == 409).toList();

                assertThat(created).as("case-variant round %d: exactly one 201", round).hasSize(1);
                assertThat(conflicts).as("case-variant round %d: exactly one 409", round).hasSize(1);
                conflicts.get(0).then()
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("TEAM_NAME_TAKEN"));

                listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", hasSize(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Tag("AC-22")
    void concurrentAddsWithSameOwnerProduceExactlyOne201AndOne409OwnerAlreadyHasTeam() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createDraftAuction(a);
                CountDownLatch go = new CountDownLatch(1);

                Callable<Response> add1 = () -> {
                    go.await();
                    return postTeam(a.accessToken(), auctionId, teamBody("Pune Panthers", o1.phone()));
                };
                Callable<Response> add2 = () -> {
                    go.await();
                    return postTeam(a.accessToken(), auctionId, teamBody("Delhi Dragons", o1.phone()));
                };

                Future<Response> f1 = pool.submit(add1);
                Future<Response> f2 = pool.submit(add2);
                go.countDown();

                List<Response> results = List.of(f1.get(), f2.get());
                List<Response> created = results.stream().filter(r -> r.statusCode() == 201).toList();
                List<Response> conflicts = results.stream().filter(r -> r.statusCode() == 409).toList();

                assertThat(created).as("round %d: exactly one 201", round).hasSize(1);
                assertThat(conflicts).as("round %d: exactly one 409", round).hasSize(1);
                conflicts.get(0).then()
                        .contentType("application/problem+json")
                        .body("errorCode", equalTo("OWNER_ALREADY_HAS_TEAM"))
                        .body("requestId", notNullValue());

                listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", hasSize(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
