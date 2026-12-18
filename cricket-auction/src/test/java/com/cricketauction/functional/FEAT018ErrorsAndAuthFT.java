package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.LiveLotTestHelper.alteredPayloadToken;
import static com.cricketauction.functional.LiveLotTestHelper.assertNoOpenLotState;
import static com.cricketauction.functional.LiveLotTestHelper.standardDraftFixture;
import static com.cricketauction.functional.LiveLotTestHelper.standardLiveFixture;
import static com.cricketauction.functional.LiveLotTestHelper.wrongIssuerToken;
import static com.cricketauction.functional.LiveLotTestHelper.withoutViewers;
import static com.cricketauction.functional.LiveLotTestHelper.wrongKeyToken;
import static com.cricketauction.functional.LiveStreamTestHelper.assertNoFullPhonesInRaw;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSnapshotEvent;
import static com.cricketauction.functional.LiveStreamTestHelper.assertSseProblem;
import static com.cricketauction.functional.LiveStreamTestHelper.assertStreamOpened;
import static com.cricketauction.functional.LiveStreamTestHelper.openStream;
import static com.cricketauction.functional.LiveStreamTestHelper.openStreamRaw;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.functional.LiveLotTestHelper.LiveFixture;
import com.cricketauction.functional.LiveStreamTestHelper.SseConnection;
import com.cricketauction.functional.LiveStreamTestHelper.SseEvent;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-018 AC-11 (and BR-1): error responses and auth rules on {@code GET /api/v1/auctions/{id}/live}.
 * Unknown/malformed/deleted auction returns 404 {@code AUCTION_NOT_FOUND} as {@code application/problem+json}
 * (no stream opened), and invalid/malformed/forged Bearer tokens return 401 {@code UNAUTHENTICATED} as
 * {@code application/problem+json} even when {@code Accept: text/event-stream} is sent.
 */
@Tag("FEAT-018")
class FEAT018ErrorsAndAuthFT extends FunctionalTestBase {

    @Test
    @Tag("AC-11")
    @Tag("BR-1")
    void unknownMalformedAndDeletedAuctionReturn404ProblemJsonBeforeOpeningStream() throws Exception {
        LiveFixture live = standardLiveFixture();
        LiveFixture draftToDelete = standardDraftFixture();
        String deletedId = draftToDelete.id();
        deleteAuction(draftToDelete.token(), deletedId).then().statusCode(204);

        String twelve = unknownAuctionId();
        List<String> badIds = List.of(twelve, twelve.substring(0, 11), twelve + "x", "1", "0", "-1", deletedId);

        int idx = 0;
        for (String badId : badIds) {
            String reqIdAnon = "ft-feat018-404-anon-" + (++idx);
            try (SseConnection anon = openStreamRaw(port, badId, null, "text/event-stream", reqIdAnon, null)) {
                assertSseProblem(anon, 404, "AUCTION_NOT_FOUND", reqIdAnon);
            }
            String reqIdAuthed = "ft-feat018-404-auth-" + idx;
            try (SseConnection authed = openStreamRaw(
                    port, badId, "Bearer " + live.token(), "text/event-stream", reqIdAuthed, null)) {
                assertSseProblem(authed, 404, "AUCTION_NOT_FOUND", reqIdAuthed);
            }
        }

        // Also without Accept header -> still 404 application/problem+json
        try (SseConnection noAccept = openStreamRaw(port, twelve, null, null, "ft-feat018-404-no-accept", null)) {
            assertSseProblem(noAccept, 404, "AUCTION_NOT_FOUND", "ft-feat018-404-no-accept");
        }
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-1")
    void invalidMalformedWrongKeyWrongIssuerAndAlteredTokensReturn401ProblemJson() throws Exception {
        LiveFixture live = standardLiveFixture();
        String wrongKey = wrongKeyToken(live.token());
        String wrongIss = wrongIssuerToken(live.token());
        String altered = alteredPayloadToken(live.token());

        List<String> badAuthHeaders = List.of(
                "Bearer abc.def.ghi",
                "Bearer ",
                "Bearer " + wrongKey,
                "Bearer " + wrongIss,
                "Bearer " + altered);

        int idx = 0;
        for (String auctionId : List.of(live.id(), unknownAuctionId())) {
            for (String badAuth : badAuthHeaders) {
                String reqId = "ft-feat018-401-" + (++idx);
                try (SseConnection conn =
                        openStreamRaw(port, auctionId, badAuth, "text/event-stream", reqId, null)) {
                    assertSseProblem(conn, 401, "UNAUTHENTICATED", reqId);
                }
            }
        }
    }

    @Test
    @Tag("AC-11")
    @Tag("BR-1")
    @Tag("EDGE")
    void anonymousAndAnyAuthenticatedRoleCanOpenPublicLiveStream() throws Exception {
        LiveFixture f = standardLiveFixture();
        TestUser unrelated = registerUserAccount("Kiran", "Desai");

        Map<String, Object> expectedSnapshot = null;
        for (String token : Arrays.asList(
                null, f.token(), f.owner(0).accessToken(), f.owner(1).accessToken(), unrelated.accessToken())) {
            try (SseConnection conn = openStream(port, f.id(), token)) {
                assertStreamOpened(conn);
                SseEvent ev = conn.nextEvent();
                assertNoFullPhonesInRaw(ev.data(), f, unrelated);
                Map<String, Object> snapshot = assertSnapshotEvent(ev, "LIVE");
                assertNoOpenLotState(snapshot, "LIVE", f, 7, 0, 0, 0);
                if (expectedSnapshot == null) {
                    expectedSnapshot = snapshot;
                } else {
                    assertThat(withoutViewers(snapshot)).isEqualTo(withoutViewers(expectedSnapshot));
                }
            }
        }
    }
}
