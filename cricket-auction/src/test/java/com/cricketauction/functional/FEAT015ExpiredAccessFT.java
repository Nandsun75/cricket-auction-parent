package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.FEAT015AuctionResultsFT.createDraftResultsFixture;
import static com.cricketauction.functional.FEAT015AuctionResultsFT.getMvp;
import static com.cricketauction.functional.FEAT015AuctionResultsFT.getPlayersResult;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.start;

import com.cricketauction.functional.FEAT015AuctionResultsFT.PlayerSpec;
import com.cricketauction.functional.FEAT015AuctionResultsFT.ResultsFixture;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-015 AC-3, BR-1 &amp; BR-8: an expired access token sent to {@code GET /api/v1/auctions/{id}/results/mvp}
 * or {@code GET /api/v1/auctions/{id}/results/players} returns 401 {@code UNAUTHENTICATED} (before paging
 * validation and 404), while anonymous reads on the same completed auction still succeed with 200.
 */
@Tag("FEAT-015")
class FEAT015ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "4s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-3")
    @Tag("BR-1")
    @Tag("BR-8")
    void expiredTokenReturns401UnauthenticatedOnBothResultsEndpointsAndPrecedesValidationAndNotFound() {
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("P1" + letters(3), "One", "BATSMAN", 2_000L, null, null),
                new PlayerSpec("P2" + letters(3), "Two", "BOWLER", null, null, null),
                new PlayerSpec("P3" + letters(3), "Three", "ALL_ROUNDER", null, null, null),
                new PlayerSpec("P4" + letters(3), "Four", "WICKET_KEEPER", null, null, null));

        ResultsFixture f = createDraftResultsFixture(specs);
        start(f.token(), f.auctionId()).then().statusCode(200);
        complete(f.token(), f.auctionId()).then().statusCode(200);

        // Deterministically expired 5 s after issue when ttl = 4 s and clock-skew = 0 s
        sleepMillis(5_000);

        assertProblem(getMvp(f.token(), f.auctionId()), 401, "UNAUTHENTICATED");
        assertProblem(getPlayersResult(f.token(), f.auctionId()), 401, "UNAUTHENTICATED");

        // BR-8 check order: expired token beats invalid paging and unknown auction id
        assertProblem(getMvp(f.token(), unknownAuctionId(), -1, 0), 401, "UNAUTHENTICATED");
        assertProblem(getPlayersResult(f.token(), unknownAuctionId(), -1, 0), 401, "UNAUTHENTICATED");

        // Anonymous reads on the same completed auction remain public and return 200
        getMvp(null, f.auctionId()).then().statusCode(200);
        getPlayersResult(null, f.auctionId()).then().statusCode(200);
    }
}
