package com.cricketauction.functional;

import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-003 AC-20 & BR-11: concurrent team adds never exceed the per-auction cap (lowered to 5
 * here; 3 existing + 5 concurrent adds across 10 fresh auctions -> always 2x 201 and 3x 409
 * TEAM_LIMIT_REACHED).
 */
@Tag("FEAT-003")
class FEAT003ConcurrencyCapFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void loweredCapOfFive(DynamicPropertyRegistry registry) {
        registry.add("app.auction.max-teams", () -> "5");
    }

    @Test
    @Tag("AC-20")
    void concurrentAddsRespectPerAuctionCapAcrossTenFreshAuctions() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        // Owners can own teams in different auctions (BR-5), so register 8 owners once and reuse across fresh auctions
        String[] ownerNames = {"Arjun", "Bhavna", "Chandra", "Deepak", "Esha", "Farhan", "Gauri", "Harish"};
        List<TestUser> owners = new ArrayList<>(8);
        for (String name : ownerNames) {
            owners.add(registerUserAccount(name, "Owner"));
        }

        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            for (int round = 0; round < 10; round++) {
                String auctionId = createDraftAuction(a);

                // Seed 3 teams sequentially
                for (int i = 0; i < 3; i++) {
                    createTeamId(a.accessToken(), auctionId, "Seed Team " + (i + 1), owners.get(i).phone());
                }

                // Launch 5 concurrent adds with distinct names and owners, reusing A's single token
                CountDownLatch go = new CountDownLatch(1);
                List<Future<Response>> futures = new ArrayList<>(5);
                for (int i = 3; i < 8; i++) {
                    final int idx = i;
                    futures.add(pool.submit(() -> {
                        go.await();
                        return postTeam(a.accessToken(), auctionId,
                                teamBody("Race Team " + idx, owners.get(idx).phone()));
                    }));
                }
                go.countDown();

                List<Response> results = new ArrayList<>(5);
                for (Future<Response> f : futures) {
                    results.add(f.get());
                }

                List<Response> created = results.stream().filter(r -> r.statusCode() == 201).toList();
                List<Response> conflicts = results.stream().filter(r -> r.statusCode() == 409).toList();

                assertThat(created).as("round %d: exactly 2 created", round).hasSize(2);
                assertThat(conflicts).as("round %d: exactly 3 rejected at cap", round).hasSize(3);

                for (Response conflict : conflicts) {
                    conflict.then()
                            .contentType("application/problem+json")
                            .body("errorCode", equalTo("TEAM_LIMIT_REACHED"))
                            .body("currentTeams", equalTo(5))
                            .body("maxTeams", equalTo(5))
                            .body("requestId", notNullValue());
                }

                listTeams(a.accessToken(), auctionId).then().statusCode(200).body("$", hasSize(5));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
