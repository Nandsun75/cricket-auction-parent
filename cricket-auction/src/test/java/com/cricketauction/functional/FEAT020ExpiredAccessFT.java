package com.cricketauction.functional;

import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.FEAT015AuctionResultsFT.createDraftResultsFixture;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerCardTestHelper.cardOf;
import static com.cricketauction.functional.PlayerCardTestHelper.getCard;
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
 * FEAT-020 AC-8, BR-1 &amp; BR-7: an expired access token sent to the player card returns 401 {@code UNAUTHENTICATED},
 * before 404 and 409, while the anonymous call on the same card still returns 200.
 */
@Tag("FEAT-020")
class FEAT020ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "4s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-8")
    @Tag("BR-1")
    @Tag("BR-7")
    void expiredTokenReturns401BeforeNotFoundAndNotCompletedWhileAnonymousStillReads() {
        List<PlayerSpec> specs = List.of(
                new PlayerSpec("P1" + letters(3), "One", "BATSMAN", 2_000L, null, null),
                new PlayerSpec("P2" + letters(3), "Two", "BOWLER", null, null, null),
                new PlayerSpec("P3" + letters(3), "Three", "ALL_ROUNDER", null, null, null),
                new PlayerSpec("P4" + letters(3), "Four", "WICKET_KEEPER", null, null, null));
        ResultsFixture done = createDraftResultsFixture(specs);
        start(done.token(), done.auctionId()).then().statusCode(200);
        complete(done.token(), done.auctionId()).then().statusCode(200);
        ResultsFixture draft = createDraftResultsFixture(specs);

        // expired 5 s after issue when ttl = 4 s and clock-skew = 0 s
        sleepMillis(5_000);

        assertProblem(getCard(done.token(), done.auctionId(), done.player(0)), 401, "UNAUTHENTICATED");
        assertProblem(getCard(done.token(), done.auctionId(), "abc"), 401, "UNAUTHENTICATED");
        assertProblem(getCard(done.token(), unknownAuctionId(), "abc"), 401, "UNAUTHENTICATED");
        assertProblem(getCard(draft.token(), draft.auctionId(), draft.player(0)), 401, "UNAUTHENTICATED");

        cardOf(getCard(null, done.auctionId(), done.player(0)));
    }
}
