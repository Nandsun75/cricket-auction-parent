package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.signedJwt;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTTP-only helpers for FEAT-030 (a guest keeps their auctions when they register or log in): register, login and
 * their verify calls with an optional {@code Authorization: Bearer <guest access token>}. Owned by the
 * functional-tester agent; never imports application classes.
 */
final class GuestUpgradeTestHelper {

    static final String REGISTER = "/api/v1/auth/register";
    static final String REGISTER_VERIFY = "/api/v1/auth/register/verify";
    static final String LOGIN = "/api/v1/auth/login";
    static final String LOGIN_VERIFY = "/api/v1/auth/login/verify";

    /** Wait between two code requests for one number (the test context's resend wait is 200 ms). */
    static final long RESEND_PAUSE_MS = 400;

    /** How long the tests allow for the auction move after verify returns (GuestMerged is handled after commit). */
    static final long MOVE_WAIT_MS = 5_000;

    private GuestUpgradeTestHelper() {}

    /** A guest session: its access and refresh token and its user id (the access token's {@code sub}). */
    record Guest(String accessToken, String refreshToken, String userId) {}

    /** Opens a fresh guest session (FEAT-029, expects 201). */
    static Guest freshGuestSession() {
        Response session = GuestTestHelper.openGuestSession("Ravi");
        String access = session.path("accessToken");
        return new Guest(access, session.path("refreshToken"), sub(access));
    }

    static String sub(String accessToken) {
        return FunctionalTestSupport.jwtPayload(accessToken).str("sub");
    }

    /** Request spec with an optional bearer: {@code null} sends no Authorization header. */
    static RequestSpecification withBearer(String token) {
        RequestSpecification spec = given().contentType(ContentType.JSON);
        return token == null ? spec : spec.header("Authorization", "Bearer " + token);
    }

    static Map<String, Object> registerBody(String first, String last, String phone) {
        return FunctionalTestSupport.registerBody(first, last, phone);
    }

    // ---------------------------------------------------------------- raw calls

    static Response sendRegister(String bearer, Object body) {
        return withBearer(bearer).body(body).post(REGISTER);
    }

    static Response sendRegisterVerify(String bearer, String challengeId, String code) {
        return withBearer(bearer).body(Map.of("challengeId", challengeId, "code", code)).post(REGISTER_VERIFY);
    }

    static Response sendLogin(String bearer, String phone) {
        return withBearer(bearer).body(Map.of("phone", phone)).post(LOGIN);
    }

    static Response sendLoginVerify(String bearer, String challengeId, String code) {
        return withBearer(bearer).body(Map.of("challengeId", challengeId, "code", code)).post(LOGIN_VERIFY);
    }

    // ---------------------------------------------------------------- whole flows (token on both calls)

    /** POST /register with the bearer (expects 202), then /register/verify with the same bearer; returns verify. */
    static Response registerWith(String bearer, String first, String last, String phone) {
        String challenge = sendRegister(bearer, registerBody(first, last, phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        return sendRegisterVerify(bearer, challenge, FunctionalTestSupport.latestCode(phone));
    }

    /** POST /login with the bearer (expects 202), then /login/verify with the same bearer; returns verify. */
    static Response loginWith(String bearer, String phone) {
        FunctionalTestSupport.sleepMillis(RESEND_PAUSE_MS);
        String challenge =
                sendLogin(bearer, phone).then().statusCode(202).extract().path("challengeId");
        return sendLoginVerify(bearer, challenge, FunctionalTestSupport.latestCode(phone));
    }

    // ---------------------------------------------------------------- auction checks

    /** Ids of the auctions in the user's own list (GET /auctions, first page). */
    static List<String> listedIds(String token) {
        Response response = listAuctions(token);
        response.then().statusCode(200);
        return response.path("items[*].id");
    }

    static boolean canManage(String token, String auctionId) {
        Response response = getAuction(token, auctionId);
        response.then().statusCode(200);
        return Boolean.TRUE.equals(response.path("canManage"));
    }

    /** Polls until the user can manage every given auction (allows {@link #MOVE_WAIT_MS} for the move). */
    static void awaitManages(String token, String... auctionIds) {
        long deadline = System.currentTimeMillis() + MOVE_WAIT_MS;
        while (true) {
            boolean all = true;
            for (String id : auctionIds) {
                all &= canManage(token, id);
            }
            if (all) {
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                for (String id : auctionIds) {
                    assertThat(canManage(token, id)).as("canManage %s within %d ms", id, MOVE_WAIT_MS).isTrue();
                }
                return;
            }
            FunctionalTestSupport.sleepMillis(200);
        }
    }

    /** Waits out the move window, so a "nothing moved" check is not passed only because the move is late. */
    static void waitOutMoveWindow() {
        FunctionalTestSupport.sleepMillis(MOVE_WAIT_MS);
    }

    // ---------------------------------------------------------------- forged guest tokens (AC-5)

    /** A copy of a real token with {@code iat}/{@code exp} in the past, correctly signed with the test secret. */
    static String expiredCopy(String realToken) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String payload = FunctionalTestSupport.jwtPayload(realToken).raw();
        payload = replaceNumber(payload, "iat", now - 3_600);
        payload = replaceNumber(payload, "exp", now - 1_800);
        return signedJwt(FunctionalTestSupport.JWT_SECRET, payload);
    }

    /** A copy of a real token, unexpired, signed with a key the app does not know. */
    static String wrongKeyCopy(String realToken) throws Exception {
        return signedJwt(
                "another-key-that-the-app-does-not-know-0123456789abcdef",
                FunctionalTestSupport.jwtPayload(realToken).raw());
    }

    private static String replaceNumber(String json, String key, long value) {
        Matcher m = Pattern.compile("(\"" + Pattern.quote(key) + "\"\\s*:\\s*)-?[0-9]+").matcher(json);
        if (!m.find()) {
            throw new AssertionError("no numeric claim " + key + " in " + json);
        }
        return m.replaceFirst("$1" + value);
    }
}
