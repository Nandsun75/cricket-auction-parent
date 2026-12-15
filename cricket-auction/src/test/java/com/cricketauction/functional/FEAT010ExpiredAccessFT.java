package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.CompleteAuctionTestHelper.assertStillLive;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.OwnerInvitationTestHelper.accept;
import static com.cricketauction.functional.OwnerInvitationTestHelper.addPlayers;
import static com.cricketauction.functional.OwnerInvitationTestHelper.auctionBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.StartAuctionTestHelper.addTeam;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.auctionVersion;
import static com.cricketauction.functional.StartAuctionTestHelper.freshAuctioneer;
import static com.cricketauction.functional.StartAuctionTestHelper.freshOwner;
import static com.cricketauction.functional.StartAuctionTestHelper.start;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-010 AC-6 (expired token): with access tokens living 4 s (clock skew 0 s), Complete with an expired token
 * returns 401 UNAUTHENTICATED before the not-found check, and the LIVE auction remains LIVE and unchanged.
 */
@Tag("FEAT-010")
class FEAT010ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "4s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-6")
    @Tag("BR-1")
    void expiredTokenIsUnauthenticated() {
        // Register team owners before A so A's 4 s token covers auction setup and Start comfortably
        TestUser o1 = freshOwner();
        TestUser o2 = freshOwner();
        TestUser a = freshAuctioneer();

        String auctionId = createAuctionId(a.accessToken(), auctionBody(2, 2, 1));
        long t1 = addTeam(a, auctionId, o1);
        long t2 = addTeam(a, auctionId, o2);
        accept(o1.accessToken(), auctionId, t1).then().statusCode(200);
        accept(o2.accessToken(), auctionId, t2).then().statusCode(200);
        addPlayers(a.accessToken(), auctionId, 4);
        start(a.accessToken(), auctionId).then().statusCode(200);
        long versionBefore = auctionVersion(auctionId);

        // Expired after 4 s ttl with 0 s clock skew
        sleepMillis(4500);

        assertProblem(complete(a.accessToken(), auctionId), 401, "UNAUTHENTICATED");
        assertProblem(complete(a.accessToken(), unknownAuctionId()), 401, "UNAUTHENTICATED");
        assertStillLive(auctionId, versionBefore);
    }
}
