package com.cricketauction.functional;

import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.get;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.OwnerInvitationTestHelper.reject;
import static com.cricketauction.functional.TeamTestHelper.createTeamId;
import static com.cricketauction.functional.TeamTestHelper.getTeam;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-017 AC-4 and BR-1: an expired access token returns 401 UNAUTHENTICATED on accept, reject, the owner's list
 * and the (public) auction GET, and the team stays PENDING.
 */
@Tag("FEAT-017")
class FEAT017ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    private static void assertUnauthenticated(Response response) {
        response.then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-4")
    void expiredTokenReturns401OnAcceptRejectListAndGet() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser o1 = registerUserAccount("Ravi", "Kumar");
        String auctionId = createAuction(a, 4, 5);
        long t1 = createTeamId(a.accessToken(), auctionId, "Hyderabad Hawks", o1.phone());

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3000);

        assertUnauthenticated(accept(o1.accessToken(), auctionId, t1));
        assertUnauthenticated(reject(o1.accessToken(), auctionId, t1));
        assertUnauthenticated(list(o1.accessToken()));
        assertUnauthenticated(get(o1.accessToken(), auctionId));
        assertUnauthenticated(get(a.accessToken(), auctionId));

        getTeam(auctionId, t1).then().statusCode(200).body("owner.status", equalTo("PENDING")).body("version", equalTo(0));
        get(null, auctionId).then().statusCode(200).body("startReadiness.ownersPending", equalTo(1));
    }
}
