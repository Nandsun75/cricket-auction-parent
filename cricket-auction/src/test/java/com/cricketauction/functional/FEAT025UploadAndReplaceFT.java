package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionImageTestHelper.ONE_MB;
import static com.cricketauction.functional.AuctionImageTestHelper.assertNoImage;
import static com.cricketauction.functional.AuctionImageTestHelper.assertServes;
import static com.cricketauction.functional.AuctionImageTestHelper.detailImageUrl;
import static com.cricketauction.functional.AuctionImageTestHelper.getImage;
import static com.cricketauction.functional.AuctionImageTestHelper.getUrl;
import static com.cricketauction.functional.AuctionImageTestHelper.putImage;
import static com.cricketauction.functional.AuctionImageTestHelper.upload;
import static com.cricketauction.functional.AuctionImageTestHelper.view;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.OwnerInvitationTestHelper.findItem;
import static com.cricketauction.functional.OwnerInvitationTestHelper.list;
import static com.cricketauction.functional.PlayerTestHelper.validJpegOfExactSize;
import static com.cricketauction.functional.PlayerTestHelper.validSmallJpeg;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static com.cricketauction.functional.TeamLogoTestHelper.validPngOfExactSize;
import static com.cricketauction.functional.TeamLogoTestHelper.validWebp;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-025 AC-1 and AC-2 (+ BR-1, BR-4): upload of PNG, JPEG and WebP, public download, {@code imageUrl} on create,
 * list, detail and edit responses ({@code null} when none), replacement changes the URL and the old image stops
 * being served, and independence between auctions.
 */
@Tag("FEAT-025")
class FEAT025UploadAndReplaceFT extends FunctionalTestBase {

    private static String draftAuction(TestUser a) {
        return OwnerInvitationTestHelper.createAuction(a, 2, 2);
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void ownerUploadsOneMbPngAndDetailShowsTheSameImageUrl() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(ONE_MB);

        Response r = putImage(a.accessToken(), id, png, "banner.png", "image/png");
        r.then().statusCode(200).body("imageUrl", org.hamcrest.Matchers.notNullValue());
        String imageUrl = r.path("imageUrl");
        assertThat(imageUrl).isNotBlank();

        // GET /auctions/{id}: anonymous (public detail) and the owner both show the same imageUrl
        assertThat((String) view(null, id).path("imageUrl")).isEqualTo(imageUrl);
        assertThat((String) view(a.accessToken(), id).path("imageUrl")).isEqualTo(imageUrl);

        // the URL the API handed out serves the uploaded bytes, and so does GET /auctions/{id}/image
        Response viaUrl = getUrl(imageUrl);
        assertThat(viaUrl.statusCode()).isEqualTo(200);
        assertThat(viaUrl.contentType()).startsWith("image/png");
        assertThat(viaUrl.asByteArray()).isEqualTo(png);
        assertServes(id, "image/png", png);
    }

    @Test
    @Tag("AC-1")
    void jpegIsAcceptedAndServedAsJpeg() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] jpeg = validJpegOfExactSize(200_000);

        upload(a.accessToken(), id, jpeg, "banner.jpg", "image/jpeg");

        assertServes(id, "image/jpeg", jpeg);
    }

    @Test
    @Tag("AC-1")
    void webpIsAcceptedAndServedAsWebp() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] webp = validWebp();

        upload(a.accessToken(), id, webp, "banner.webp", "image/webp");

        assertServes(id, "image/webp", webp);
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void contentTypeComesFromTheFileContentNotFromTheNameOrDeclaredType() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(50_000);

        upload(a.accessToken(), id, png, "banner.jpg", "image/jpeg");
        assertServes(id, "image/png", png);

        byte[] jpeg = validSmallJpeg();
        upload(a.accessToken(), id, jpeg, "banner.png", "application/octet-stream");
        assertServes(id, "image/jpeg", jpeg);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-2")
    void anyoneCanDownloadIncludingAnonymousOtherAuctioneerAndTeamOwner() {
        TestUser a = registerUserAccount("Asha", "Rao");
        TestUser other = registerUserAccount("Bala", "Nair");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(30_000);
        upload(a.accessToken(), id, png, "b.png", "image/png");

        for (String token : new String[] {null, a.accessToken(), other.accessToken()}) {
            Response r = getImage(token, id);
            assertThat(r.statusCode()).isEqualTo(200);
            assertThat(r.contentType()).startsWith("image/png");
            assertThat(r.asByteArray()).isEqualTo(png);
        }
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-1")
    void downloadCarriesCacheHeaders() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        upload(a.accessToken(), id, validPngOfExactSize(30_000), "b.png", "image/png");

        Response r = getImage(id);
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.header("Cache-Control")).isNotBlank();
    }

    // ------------------------------------------------------------------ BR-4 imageUrl on responses

    @Test
    @Tag("AC-1")
    @Tag("BR-4")
    void imageUrlIsPresentAndNullOnCreateDetailAndListWhenThereIsNoImage() {
        TestUser a = registerUserAccount("Asha", "Rao");
        Response created = createAuction(a.accessToken(), validCreateBody());
        String id = created.path("id");

        created.then().body("$", hasKey("imageUrl")).body("imageUrl", nullValue());
        view(null, id).then().body("$", hasKey("imageUrl")).body("imageUrl", nullValue());
        view(a.accessToken(), id).then().body("$", hasKey("imageUrl")).body("imageUrl", nullValue());

        Map<String, Object> item = findItem(list(a.accessToken()), id);
        assertThat(item).isNotNull().containsKey("imageUrl");
        assertThat(item.get("imageUrl")).isNull();
        assertNoImage(id);
    }

    @Test
    @Tag("AC-1")
    @Tag("BR-4")
    void imageUrlIsOnListDetailAndEditResponseOnceUploaded() {
        TestUser a = registerUserAccount("Asha", "Rao");
        Map<String, Object> body = validCreateBody();
        String id = createAuction(a.accessToken(), body).path("id");
        String imageUrl = upload(a.accessToken(), id, validPngOfExactSize(30_000), "b.png", "image/png");

        Map<String, Object> item = findItem(list(a.accessToken()), id);
        assertThat(item).isNotNull();
        assertThat(item.get("imageUrl")).isEqualTo(imageUrl);

        Response detail = view(a.accessToken(), id);
        assertThat((String) detail.path("imageUrl")).isEqualTo(imageUrl);

        // editing the auction keeps the image
        Response edited = putAuction(a.accessToken(), id, editBody(body, detail.path("version")));
        assertThat(edited.statusCode()).as(edited.asString()).isEqualTo(200);
        assertThat((String) edited.path("imageUrl")).isEqualTo(imageUrl);
        assertServes(id, "image/png", validPngOfExactSize(30_000));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void imageOfOneAuctionDoesNotAppearOnAnother() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String first = draftAuction(a);
        String second = draftAuction(a);
        byte[] png = validPngOfExactSize(30_000);
        byte[] jpeg = validSmallJpeg();

        upload(a.accessToken(), first, png, "one.png", "image/png");
        assertNoImage(second);

        upload(a.accessToken(), second, jpeg, "two.jpg", "image/jpeg");
        assertServes(first, "image/png", png);
        assertServes(second, "image/jpeg", jpeg);
        assertThat(detailImageUrl(first)).isNotEqualTo(detailImageUrl(second));
    }

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    void replacingTheImageChangesTheUrlAndTheOldImageIsNoLongerServed() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] oldPng = validPngOfExactSize(40_000);
        byte[] newJpeg = validJpegOfExactSize(60_000);

        String oldUrl = upload(a.accessToken(), id, oldPng, "old.png", "image/png");
        String newUrl = upload(a.accessToken(), id, newJpeg, "new.jpg", "image/jpeg");

        assertThat(newUrl).isNotEqualTo(oldUrl);
        assertThat(detailImageUrl(id)).isEqualTo(newUrl);
        Map<String, Object> item = findItem(list(a.accessToken()), id);
        assertThat(item.get("imageUrl")).isEqualTo(newUrl);

        assertServes(id, "image/jpeg", newJpeg);
        Response viaNew = getUrl(newUrl);
        assertThat(viaNew.statusCode()).isEqualTo(200);
        assertThat(viaNew.asByteArray()).isEqualTo(newJpeg);

        // the old image is gone: the old URL either no longer resolves or no longer returns the old bytes
        Response viaOld = getUrl(oldUrl);
        if (viaOld.statusCode() == 200) {
            assertThat(viaOld.asByteArray()).isNotEqualTo(oldPng);
        }
    }

    @Test
    @Tag("AC-2")
    @Tag("BR-4")
    void uploadingTheSameFileAgainStillChangesTheUrl() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(40_000);

        String first = upload(a.accessToken(), id, png, "b.png", "image/png");
        String second = upload(a.accessToken(), id, png, "b.png", "image/png");

        assertThat(second).isNotEqualTo(first);
        assertThat(detailImageUrl(id)).isEqualTo(second);
        assertServes(id, "image/png", png);
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void severalReplacementsAlwaysServeTheLatestImageWithItsOwnContentType() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        byte[] png = validPngOfExactSize(40_000);
        byte[] jpeg = validSmallJpeg();
        byte[] webp = validWebp();

        String u1 = upload(a.accessToken(), id, png, "1.png", "image/png");
        assertServes(id, "image/png", png);
        String u2 = upload(a.accessToken(), id, jpeg, "2.jpg", "image/jpeg");
        assertServes(id, "image/jpeg", jpeg);
        String u3 = upload(a.accessToken(), id, webp, "3.webp", "image/webp");
        assertServes(id, "image/webp", webp);

        assertThat(java.util.Set.of(u1, u2, u3)).hasSize(3);
        assertThat(detailImageUrl(id)).isEqualTo(u3);
    }

    // ------------------------------------------------------------------ EDGE: auction removed

    @Test
    @Tag("EDGE")
    void imageOfADeletedAuctionIsGone() {
        TestUser a = registerUserAccount("Asha", "Rao");
        String id = draftAuction(a);
        upload(a.accessToken(), id, validPngOfExactSize(30_000), "b.png", "image/png");

        deleteAuction(a.accessToken(), id).then().statusCode(204);

        assertProblem(getImage(id), 404, "AUCTION_NOT_FOUND");
        assertProblem(
                putImage(a.accessToken(), id, validPngOfExactSize(30_000), "b.png", "image/png"),
                404,
                "AUCTION_NOT_FOUND");
    }
}
