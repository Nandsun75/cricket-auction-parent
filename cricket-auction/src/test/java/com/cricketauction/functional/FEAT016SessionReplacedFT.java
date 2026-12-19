package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.response.Response;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-016: one active session per user, default configuration (60 s grace, 15 min access token). Resend wait
 * shortened to 200 ms and the hourly per-number limit raised so one number can log in several times.
 * "Phone 1/2/3" are separate logins of the same number.
 */
@Tag("FEAT-016")
class FEAT016SessionReplacedFT extends FunctionalTestBase {

    static final String REPLACED_DETAIL = "You were signed out because you signed in on another phone.";

    @DynamicPropertySource
    static void shortResendAndHighHourly(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }

    /** Logs the (registered) number in on another phone: /login + /login/verify, expects 200. */
    private static Response loginOnAnotherPhone(String phone) {
        sleepMillis(400);
        String challenge = requestLogin(phone);
        Response response = loginVerify(challenge, latestCode(phone));
        response.then().statusCode(200);
        return response;
    }

    private static void assertReplaced(Response response) {
        response.then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("SESSION_REPLACED"))
                .body("detail", equalTo(REPLACED_DETAIL))
                .body("status", equalTo(401))
                .body("title", equalTo("Unauthorized"))
                .body("type", equalTo("https://cricketauction.dev/problems/session-replaced"))
                .body("requestId", notNullValue());
    }

    private static void assertInvalid(Response response) {
        response.then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
    }

    private static String registerAndGetRefresh(String phone) {
        Response registration = registerUser("Ravi", "Kumar", phone);
        registration.then().statusCode(201);
        return registration.path("refreshToken");
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void aLoginOnAnotherPhoneSignsTheFirstPhoneOut() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);

        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(r1));
        refresh(r2).then().statusCode(200).body("tokenType", equalTo("Bearer"));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void aReplacedTokenStaysReplacedOnRepeatedRefreshesAndTheNewSessionIsUntouched() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(r1));
        assertReplaced(refresh(r1));
        assertReplaced(refresh(r1));

        String r2b = refresh(r2).then().statusCode(200).extract().path("refreshToken");
        refresh(r2b).then().statusCode(200);
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void theReplacedResponseNeverEchoesTheTokenOrThePhone() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        loginOnAnotherPhone(n);

        Response response = refresh(r1);

        assertReplaced(response);
        assertThat(response.asString()).doesNotContain(r1).doesNotContain(n);
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void aLoginWithTheNewestSessionRefreshedStillReplacesTheOlderPhone() {
        // phone 1 first rotated twice (R1 -> R1' -> R1''), then phone 2 logs in
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        String r1b = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        String r1c = refresh(r1b).then().statusCode(200).extract().path("refreshToken");

        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(r1c)); // current token of the replaced session
        assertReplaced(refresh(r1b)); // previous token (BR-8a)
        refresh(r2).then().statusCode(200);
    }

    @Test
    @Tag("BR-8a")
    @Tag("EDGE")
    void aTokenOlderThanThePreviousOneOfAReplacedSessionIsInvalidNotReplaced() {
        // BR-8a: only the current or the previous token of the replaced row answers SESSION_REPLACED
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        String r1b = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        refresh(r1b).then().statusCode(200); // R1'' ; R1 is now two rotations old

        loginOnAnotherPhone(n);

        assertInvalid(refresh(r1));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void anUnknownTokenIsStillInvalidAfterAReplacement() {
        String n = freshPhone();
        registerAndGetRefresh(n);
        loginOnAnotherPhone(n);

        assertInvalid(refresh("this-token-never-existed-1234567890123456789012"));
    }

    // ------------------------------------------------------------------ AC-2

    @Test
    @Tag("AC-2")
    void aKnownNumberLoggedInThroughRegisterReplacesTheOldPhone() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        sleepMillis(400);

        Response second = secondSession(n); // /register + /register/verify for a known number: 200

        second.then().statusCode(200);
        String r2 = second.path("refreshToken");
        assertReplaced(refresh(r1));
        refresh(r2).then().statusCode(200);
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void aRegisterFlowSessionIsReplacedByALaterLogin() {
        String n = freshPhone();
        String first = registerAndGetRefresh(n);
        sleepMillis(400);
        Response viaRegister = secondSession(n);
        viaRegister.then().statusCode(200);
        String viaRegisterRefresh = viaRegister.path("refreshToken");

        String r3 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(first));
        assertReplaced(refresh(viaRegisterRefresh));
        refresh(r3).then().statusCode(200);
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void aBrandNewRegistrationHasNothingToReplaceAndWorks() {
        String n = freshPhone();

        String r1 = registerAndGetRefresh(n);

        refresh(r1).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-3 (BR-2)

    @Test
    @Tag("AC-3")
    void requestingCodesAndWrongCodesNeverSignTheSessionOut() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        sleepMillis(400);

        String login = requestLogin(n); // 202
        String right = latestCode(n);
        loginVerify(login, wrongCodeFor(right)).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));

        refresh(r1).then().statusCode(200);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void aRegisterCodeRequestForAKnownNumberDoesNotSignTheSessionOutUntilVerified() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        sleepMillis(400);

        String challenge = requestCode("Ravi", "Kumar", n); // 202, never verified
        String rightCode = latestCode(n);
        verify(challenge, wrongCodeFor(rightCode)).then().statusCode(401);

        String r1b = refresh(r1).then().statusCode(200).extract().path("refreshToken");
        refresh(r1b).then().statusCode(200);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void aRefusedLoginRequestDoesNotSignTheSessionOut() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);

        postLogin(Map.of("phone", "12345")).then().statusCode(400); // invalid number: refused
        postLogin(Map.of("phone", freshPhone())).then().statusCode(404); // unknown number: refused

        refresh(r1).then().statusCode(200);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void aDeadChallengeAfterThreeWrongTriesDoesNotSignTheSessionOut() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        sleepMillis(400);
        String login = requestLogin(n);
        String right = latestCode(n);
        String wrong = wrongCodeFor(right);
        for (int i = 0; i < 3; i++) {
            loginVerify(login, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));
        }
        loginVerify(login, right).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));

        refresh(r1).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-5

    @Test
    @Tag("AC-5")
    void noGraceForAReplacedSessionNeitherForTheRotatedNorThePreviousToken() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        String r1b = refresh(r1).then().statusCode(200).extract().path("refreshToken"); // R1 -> R1' (< 60 s)

        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(r1b));
        assertReplaced(refresh(r1)); // inside the 60 s grace: BR-8a
        refresh(r2).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void logoutFromTheOldPhoneIsInvalidRefreshTokenAndTheNewSessionSurvives() {
        String n = freshPhone();
        Response phone1 = registerUser("Ravi", "Kumar", n);
        phone1.then().statusCode(201);
        String a1 = phone1.path("accessToken");
        String r1 = phone1.path("refreshToken");
        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        logout(a1, r1)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"))
                .body("requestId", notNullValue());

        refresh(r2).then().statusCode(200);
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void theOldPhoneLogoutDoesNotChangeTheReplacedAnswerOfRefresh() {
        String n = freshPhone();
        Response phone1 = registerUser("Ravi", "Kumar", n);
        phone1.then().statusCode(201);
        loginOnAnotherPhone(n);

        logout(phone1.path("accessToken"), phone1.path("refreshToken")).then().statusCode(401);

        assertReplaced(refresh(phone1.path("refreshToken")));
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void theNewPhoneCanLogOutNormally() {
        String n = freshPhone();
        registerAndGetRefresh(n);
        Response phone2 = loginOnAnotherPhone(n);

        logout(phone2.path("accessToken"), phone2.path("refreshToken")).then().statusCode(204);

        assertInvalid(refresh(phone2.path("refreshToken")));
    }

    // ------------------------------------------------------------------ AC-7

    @Test
    @Tag("AC-7")
    void threePhonesLeaveOnlyTheLastSession() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        String r2 = loginOnAnotherPhone(n).path("refreshToken");
        String r3 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(r1)); // phone 1 keeps SESSION_REPLACED after a later login (S-1)
        assertReplaced(refresh(r2));
        refresh(r3).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-8

    @Test
    @Tag("AC-8")
    void backToTheFirstPhoneReplacesTheSecond() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        String r1new = loginOnAnotherPhone(n).path("refreshToken"); // phone 1 logs in again

        refresh(r1new).then().statusCode(200);
        assertReplaced(refresh(r2));
        assertReplaced(refresh(r1)); // the very first token is still a replaced session
    }

    // ------------------------------------------------------------------ AC-9

    @Test
    @Tag("AC-9")
    void aLoggedOutSessionKeepsItsReasonWhenANewLoginHappens() {
        String n = freshPhone();
        Response phone1 = registerUser("Ravi", "Kumar", n);
        phone1.then().statusCode(201);
        String a1 = phone1.path("accessToken");
        String r1 = phone1.path("refreshToken");
        logout(a1, r1).then().statusCode(204);

        String r2 = loginOnAnotherPhone(n).path("refreshToken");

        assertInvalid(refresh(r1));
        refresh(r2).then().statusCode(200);
    }

    @Test
    @Tag("AC-9")
    @Tag("EDGE")
    void aLogoutBetweenTwoLoginsKeepsEachReason() {
        String n = freshPhone();
        Response phone1 = registerUser("Ravi", "Kumar", n);
        phone1.then().statusCode(201);
        String r1 = phone1.path("refreshToken");
        Response phone2 = loginOnAnotherPhone(n); // phone 1 replaced
        String r2 = phone2.path("refreshToken");
        logout(phone2.path("accessToken"), r2).then().statusCode(204); // phone 2 logged out

        String r3 = loginOnAnotherPhone(n).path("refreshToken");

        assertReplaced(refresh(r1));
        assertInvalid(refresh(r2));
        refresh(r3).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-11

    @Test
    @Tag("AC-11")
    void otherUsersSessionsAreNeverTouched() {
        String u = freshPhone();
        String v = freshPhone();
        String ru = registerAndGetRefresh(u);
        String rv = registerAndGetRefresh(v);

        String rv2 = loginOnAnotherPhone(v).path("refreshToken");

        refresh(ru).then().statusCode(200);
        assertReplaced(refresh(rv));
        refresh(rv2).then().statusCode(200);
    }

    @Test
    @Tag("AC-11")
    @Tag("EDGE")
    void aReplacedTokenOfOneUserIsNotAffectedByAnotherUsersLogin() {
        String u = freshPhone();
        String v = freshPhone();
        String ru = registerAndGetRefresh(u);
        String ru2 = loginOnAnotherPhone(u).path("refreshToken");
        registerAndGetRefresh(v);
        loginOnAnotherPhone(v);

        assertReplaced(refresh(ru));
        refresh(ru2).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-12

    @Test
    @Tag("AC-12")
    void aNonJsonContentTypeIs415EvenForAReplacedToken() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        loginOnAnotherPhone(n);

        given().contentType("text/plain").body("{\"refreshToken\":\"" + r1 + "\"}").post(REFRESH)
                .then()
                .statusCode(415)
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"))
                .body("requestId", notNullValue());

        assertReplaced(refresh(r1)); // only a well-formed request reaches SESSION_REPLACED
    }

    @Test
    @Tag("AC-12")
    void aNullBodyIs400WithoutFieldErrorsEvenForAReplacedToken() {
        String n = freshPhone();
        String r1 = registerAndGetRefresh(n);
        loginOnAnotherPhone(n);

        given().contentType("application/json").body("null").post(REFRESH)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors", nullValue());

        assertReplaced(refresh(r1));
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void aBlankTokenIs400NotReplaced() {
        String n = freshPhone();
        registerAndGetRefresh(n);
        loginOnAnotherPhone(n);

        postRefresh(Map.of("refreshToken", "   ")).then().statusCode(400).body("errorCode", equalTo("VALIDATION_FAILED"));
    }

    // ------------------------------------------------------------------ EDGE (concurrency)

    @Test
    @Tag("EDGE")
    @Tag("BR-1")
    void aLoginRacingARefreshOfTheOldPhoneLeavesExactlyOneActiveSession() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int run = 0; run < 8; run++) {
                String n = freshPhone();
                String r1 = registerAndGetRefresh(n);
                sleepMillis(400);
                String challenge = requestLogin(n);
                String code = latestCode(n);
                CountDownLatch go = new CountDownLatch(1);
                Future<Response> login = pool.submit(() -> {
                    go.await();
                    return loginVerify(challenge, code);
                });
                Future<Response> oldPhone = pool.submit(() -> {
                    go.await();
                    return refresh(r1);
                });
                go.countDown();
                Response loginResponse = login.get();
                Response refreshResponse = oldPhone.get();

                assertThat(loginResponse.statusCode()).as("run %d: login", run).isEqualTo(200);
                assertThat(refreshResponse.statusCode()).as("run %d: old phone refresh", run).isIn(200, 401);
                String r2 = loginResponse.path("refreshToken");
                refresh(r2).then().statusCode(200);
                assertReplaced(refresh(r1));
                if (refreshResponse.statusCode() == 200) {
                    assertReplaced(refresh(refreshResponse.path("refreshToken")));
                } else {
                    assertThat((String) refreshResponse.path("errorCode")).isEqualTo("SESSION_REPLACED");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
