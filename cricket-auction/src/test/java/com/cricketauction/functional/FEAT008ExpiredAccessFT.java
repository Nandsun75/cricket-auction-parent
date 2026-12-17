package com.cricketauction.functional;

import static com.cricketauction.functional.OwnerInvitationTestHelper.createAuction;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.assertStillDraft;
import static com.cricketauction.functional.StartAuctionTestHelper.start;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-008 AC-14 (expired token): with access tokens living 2 s, Start with an expired token is 401
 * UNAUTHENTICATED, before the not-found check, and the auction stays DRAFT.
 */
@Tag("FEAT-008")
class FEAT008ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-14")
    void expiredTokenIsUnauthenticated() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String auctionId = createAuction(a, 4, 5);

        // Expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3000);

        assertProblem(start(a.accessToken(), auctionId), 401, "UNAUTHENTICATED");
        assertProblem(start(a.accessToken(), unknownAuctionId()), 401, "UNAUTHENTICATED");
        assertStillDraft(auctionId, 0);
    }
}
