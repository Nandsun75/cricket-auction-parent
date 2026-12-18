package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionImageTestHelper.assertNoImage;
import static com.cricketauction.functional.AuctionImageTestHelper.assertServes;
import static com.cricketauction.functional.AuctionImageTestHelper.detailImageUrl;
import static com.cricketauction.functional.AuctionImageTestHelper.getImage;
import static com.cricketauction.functional.AuctionImageTestHelper.imagePath;
import static com.cricketauction.functional.AuctionImageTestHelper.putImage;
import static com.cricketauction.functional.AuctionImageTestHelper.upload;
import static com.cricketauction.functional.AuctionImageTestHelper.view;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.randomForgedSub;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.CompleteAuctionTestHelper.complete;
import static com.cricketauction.functional.CompleteAuctionTestHelper.completedFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.draftFixture;
import static com.cricketauction.functional.CompleteAuctionTestHelper.liveFixture;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.OwnerInvitationTestHelper.unknownAuctionId;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.StartAuctionTestHelper.together;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.CompleteAuctionTestHelper.Fixture;
import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-025 AC-5, AC-6, BR-2, BR-3 and BR-4: owner-only upload (another auctioneer, a team owner, anonymous and bad
 * tokens refused), not-found auctions and auctions without an image, upload and {@code imageUrl} in DRAFT, LIVE and
 * COMPLETED, and two simultaneous uploads.
 */
@Tag("FEAT-025")
class FEAT025AccessStateAndConcurrencyFT extends FunctionalTestBase {

    private static String draftAuction(TestUser a) {
        return OwnerInvitationTestHelper.createAuction(a, 2, 2);
    }

    // ------------------------------------------------------------------ AC-5 ownership

    @Test
    @Tag("AC-5")
    void anotherAuctioneerCannotUploadAndTheAuctionStaysUnchanged() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        String id = draftAuction(a);

        assertProblem(
                putImage(b.accessToken(), id, validPngOfExactSize(30_000), "b.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");

        assertNoImage(id);
    }

    @Test
    @Tag("AC-5")
    void anotherAuctioneerCannotReplaceAnExistingImage() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        String id = draftAuction(a);
        byte[] original = validPngOfExactSize(30_000);
        String url = upload(a.accessToken(), id, original, "a.png", "image/png");

        assertProblem(
                putImage(b.accessToken(), id, validSmallJpeg(), "b.jpg", "image/jpeg"), 403, "NOT_AUCTION_OWNER");

        assertThat(detailImageUrl(id)).isEqualTo(url);
        assertServes(id, "image/png", original);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void aTeamOwnerCannotUploadOrReplace() {
        Fixture f = draftFixture();
        TestUser teamOwner = f.owner(0);
        assertProblem(
                putImage(teamOwner.accessToken(), f.id(), validPngOfExactSize(30_000), "o.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");
        assertNoImage(f.id());

        byte[] original = validSmallJpeg();
        upload(f.token(), f.id(), original, "a.jpg", "image/jpeg");
        assertProblem(
                putImage(teamOwner.accessToken(), f.id(), validPngOfExactSize(30_000), "o.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");
        assertServes(f.id(), "image/jpeg", original);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void noTokenOrABadTokenCannotUpload() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(30_000);

        assertProblem(putImage(null, id, png, "a.png", "image/png"), 401, "UNAUTHENTICATED");

        long now = Instant.now().getEpochSecond();
        String forged = signedJwt(
                "wrong-key-that-is-at-least-32-bytes-long-for-hs256",
                "{\"sub\":\"" + randomForgedSub() + "\",\"iss\":\"cricket-auction\",\"roles\":[\"AUCTIONEER\"],"
                        + "\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        for (String header : List.of("Bearer abc.def.ghi", "Bearer ", "Bearer " + forged, "Basic dXNlcjpwYXNz")) {
            Response put = given().header("Authorization", header)
                    .multiPart("file", "a.png", png, "image/png")
                    .put(imagePath(id));
            assertProblem(put, 401, "UNAUTHENTICATED");
        }

        assertNoImage(id);
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void aBadTokenOnDownloadIsRefusedWith401WhileNoTokenIsPublic() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(30_000);
        upload(a.accessToken(), id, png, "a.png", "image/png");

        assertServes(id, "image/png", png); // anonymous
        assertProblem(
                given().header("Authorization", "Bearer abc.def.ghi").get(imagePath(id)), 401, "UNAUTHENTICATED");
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void nonOwnerWithAnInvalidOrOversizedFileGets403Not415Or413() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        String id = draftAuction(a);

        assertProblem(
                putImage(b.accessToken(), id, PlayerTestHelper.samplePdf(), "a.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putImage(b.accessToken(), id, validPngOfExactSize(6 * 1024 * 1024), "big.png", "image/png"),
                403,
                "NOT_AUCTION_OWNER");
        assertProblem(
                putImage(b.accessToken(), id, new byte[0], "e.png", "image/png"), 403, "NOT_AUCTION_OWNER");
        assertNoImage(id);
    }

    @Test
    @Tag("AC-5")
    @Tag("BR-2")
    void aGuestWhoOwnsTheAuctionCanUploadAndAnotherGuestCannot() {
        TestUser owner = GuestTestHelper.freshGuest();
        TestUser otherGuest = GuestTestHelper.freshGuest();
        String id = createAuction(owner.accessToken(), validCreateBody()).path("id");
        byte[] png = validPngOfExactSize(30_000);

        assertProblem(putImage(otherGuest.accessToken(), id, png, "a.png", "image/png"), 403, "NOT_AUCTION_OWNER");
        assertNoImage(id);

        upload(owner.accessToken(), id, png, "a.png", "image/png");
        assertServes(id, "image/png", png);
    }

    // ------------------------------------------------------------------ AC-6 and not found

    @Test
    @Tag("AC-6")
    void auctionWithoutImageReturns404ImageNotFoundForAnonymousAndSignedInUsers() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser b = registerUserAccount("Bala", "Nair");
        String id = draftAuction(a);

        Response anonymous = given().header("X-Request-Id", "ft-feat025-no-image").get(imagePath(id));
        anonymous.then().header("X-Request-Id", equalTo("ft-feat025-no-image"));
        assertProblem(anonymous, 404, "IMAGE_NOT_FOUND");
        assertProblem(getImage(a.accessToken(), id), 404, "IMAGE_NOT_FOUND");
        assertProblem(getImage(b.accessToken(), id), 404, "IMAGE_NOT_FOUND");
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void unknownAuctionIdsReturn404AuctionNotFoundOnUploadAndDownload() {
        TestUser a = registerUserAccount("Asha", "Rao");
        byte[] png = validPngOfExactSize(30_000);

        for (String bad : List.of(unknownAuctionId(), "1", "abc", "0", "-1")) {
            assertProblem(putImage(a.accessToken(), bad, png, "a.png", "image/png"), 404, "AUCTION_NOT_FOUND");
            assertProblem(getImage(bad), 404, "AUCTION_NOT_FOUND");
            assertProblem(getImage(a.accessToken(), bad), 404, "AUCTION_NOT_FOUND");
        }
    }

    // ------------------------------------------------------------------ BR-3 and BR-4 per state

    @Test
    @Tag("BR-3")
    void imageCanBeUploadedAndReplacedWhileLiveWithoutChangingTheAuctionState() {
        Fixture f = liveFixture();
        byte[] png = validPngOfExactSize(30_000);
        byte[] jpeg = validSmallJpeg();

        String first = upload(f.token(), f.id(), png, "a.png", "image/png");
        assertThat(view(null, f.id()).<String>path("status")).isEqualTo("LIVE");
        assertThat(detailImageUrl(f.id())).isEqualTo(first);
        assertServes(f.id(), "image/png", png);

        String second = upload(f.token(), f.id(), jpeg, "b.jpg", "image/jpeg");
        assertThat(second).isNotEqualTo(first);
        assertThat(view(f.token(), f.id()).<String>path("status")).isEqualTo("LIVE");
        assertServes(f.id(), "image/jpeg", jpeg);
        assertThat(findItem(list(f.token()), f.id()).get("imageUrl")).isEqualTo(second);
    }

    @Test
    @Tag("BR-4")
    @Tag("BR-2")
    void anonymousDetailAndDownloadKeepTheImageWhileLive() {
        Fixture f = liveFixture();
        byte[] png = validPngOfExactSize(30_000);
        String url = upload(f.token(), f.id(), png, "a.png", "image/png");

        assertThat(view(null, f.id()).<String>path("status")).isEqualTo("LIVE");
        assertThat(detailImageUrl(f.id())).isEqualTo(url);
        assertServes(f.id(), "image/png", png);
    }

    @Test
    @Tag("BR-3")
    void imageCanBeUploadedAndReplacedWhenCompleted() {
        Fixture f = completedFixture();
        byte[] png = validPngOfExactSize(30_000);
        byte[] jpeg = validSmallJpeg();

        String first = upload(f.token(), f.id(), png, "a.png", "image/png");
        assertThat(view(null, f.id()).<String>path("status")).isEqualTo("COMPLETED");
        assertThat(detailImageUrl(f.id())).isEqualTo(first);

        String second = upload(f.token(), f.id(), jpeg, "b.jpg", "image/jpeg");
        assertThat(second).isNotEqualTo(first);
        assertServes(f.id(), "image/jpeg", jpeg);
        assertThat(view(null, f.id()).<String>path("status")).isEqualTo("COMPLETED");
        assertThat(findItem(list(f.token()), f.id()).get("imageUrl")).isEqualTo(second);
    }

    @Test
    @Tag("BR-3")
    @Tag("BR-2")
    void ownershipAndFileChecksStillApplyWhenLiveAndCompleted() {
        for (Fixture f : List.of(liveFixture(), completedFixture())) {
            byte[] original = validPngOfExactSize(30_000);
            upload(f.token(), f.id(), original, "a.png", "image/png");

            assertProblem(
                    putImage(f.owner(0).accessToken(), f.id(), validSmallJpeg(), "o.jpg", "image/jpeg"),
                    403,
                    "NOT_AUCTION_OWNER");
            assertProblem(
                    putImage(f.token(), f.id(), PlayerTestHelper.samplePdf(), "a.png", "image/png"),
                    415,
                    "IMAGE_INVALID_TYPE");
            assertServes(f.id(), "image/png", original);
        }
    }

    @Test
    @Tag("BR-4")
    void completeResponseAndCompletedDetailCarryTheImageUrl() {
        Fixture withImage = liveFixture();
        String url = upload(withImage.token(), withImage.id(), validPngOfExactSize(30_000), "a.png", "image/png");
        Response completed = complete(withImage.token(), withImage.id());
        completed.then().statusCode(200);
        assertThat((String) completed.path("imageUrl")).isEqualTo(url);
        assertThat(detailImageUrl(withImage.id())).isEqualTo(url);

        Fixture noImage = liveFixture();
        Response completedNoImage = complete(noImage.token(), noImage.id());
        completedNoImage.then().statusCode(200);
        assertThat(completedNoImage.asString()).contains("\"imageUrl\":null");
        assertNoImage(noImage.id());
    }

    @Test
    @Tag("BR-4")
    void imageUrlIsInTheListOfEveryStateAndNullWithoutImage() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String draftWith = draftAuction(a);
        String draftWithout = draftAuction(a);
        String url = upload(a.accessToken(), draftWith, validPngOfExactSize(30_000), "a.png", "image/png");

        Map<String, Object> with = findItem(list(a.accessToken()), draftWith);
        Map<String, Object> without = findItem(list(a.accessToken()), draftWithout);
        assertThat(with.get("imageUrl")).isEqualTo(url);
        assertThat(without).containsKey("imageUrl");
        assertThat(without.get("imageUrl")).isNull();
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    @Tag("EDGE")
    void twoSimultaneousUploadsLeaveOneConsistentImage() throws Exception {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(300_000);
        byte[] jpeg = validSmallJpeg();

        List<Response> rs = together(
                () -> putImage(a.accessToken(), id, png, "a.png", "image/png"),
                () -> putImage(a.accessToken(), id, jpeg, "b.jpg", "image/jpeg"));

        // Q55: both uploads succeed, last one wins
        for (Response r : rs) {
            assertThat(r.statusCode()).as(r.asString()).isEqualTo(200);
        }

        // the stored image is exactly one of the two uploads (never a mix), served with its own content type,
        // and the detail imageUrl matches the image that is served
        String url = detailImageUrl(id);
        assertThat(url).isNotBlank();
        Response served = getImage(id);
        assertThat(served.statusCode()).isEqualTo(200);
        byte[] bytes = served.asByteArray();
        if (served.contentType().startsWith("image/png")) {
            assertThat(bytes).isEqualTo(png);
        } else {
            assertThat(served.contentType()).startsWith("image/jpeg");
            assertThat(bytes).isEqualTo(jpeg);
        }
        Response viaUrl = AuctionImageTestHelper.getUrl(url);
        assertThat(viaUrl.statusCode()).isEqualTo(200);
        assertThat(viaUrl.asByteArray()).isEqualTo(bytes);
    }
}
