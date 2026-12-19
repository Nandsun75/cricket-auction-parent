package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-011 login challenges and POST /api/v1/auth/login/verify, on a context with the resend wait
 * shortened to 200 ms (so a registered number can log in without a 30 s pause) and the per-number
 * hourly limit raised, so AC-13's five code requests for one number hit only the wrong-try budget.
 * Everything else keeps its default (validity 300 s, 10 wrong tries, daily limit).
 */
@Tag("FEAT-011")
class FEAT011LoginVerifyFT extends FunctionalTestBase {

    private static final long WAIT_MS = 400;
    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    @DynamicPropertySource
    static void shortResendAndHighHourly(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
        registry.add("app.security.otp.per-number.hourly", () -> "1000");
    }

    /** Registers the number, waits out the (short) resend wait and returns a login challenge id. */
    private static String loginChallengeFor(String first, String last, String phone) {
        registerUser(first, last, phone).then().statusCode(201);
        sleepMillis(WAIT_MS);
        return requestLogin(phone);
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void loginOfARegisteredNumberGivesAChallengeAndIssuesACode() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(WAIT_MS);

        Response response = postLogin(Map.of("phone", n));

        response.then()
                .statusCode(202)
                .body("challengeId", matchesPattern(UUID_PATTERN))
                .body("expiresIn", equalTo(300))
                .body("resendAfter", notNullValue());
        assertThat(codesFor(n)).hasSize(2);
        assertThat(response.asString()).doesNotContain(latestCode(n));
        assertThat(response.asString()).doesNotContain(n);
        assertThat(response.asString()).doesNotContainIgnoringCase("code\"");
    }

    @Test
    @Tag("AC-1")
    void theChallengeIdIsReturnedInLowerCase() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);

        assertThat(challenge).isEqualTo(challenge.toLowerCase());
        org.hamcrest.MatcherAssert.assertThat(challenge, matchesPattern(UUID_PATTERN));
    }

    @Test
    @Tag("AC-1")
    void loginNeedsNoAuthorizationHeader() {
        // AC-1 states it explicitly: no Authorization header
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(WAIT_MS);

        given().contentType(ContentType.JSON)
                .body(Map.of("phone", n))
                .post(LOGIN)
                .then()
                .statusCode(202);
    }

    // ------------------------------------------------------------------ AC-4

    @Test
    @Tag("AC-4")
    void rightCodeGivesTheSessionBodyWithTheStoredNames() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String registrationSub = jwtPayload(registration.path("accessToken").toString()).str("sub");
        sleepMillis(WAIT_MS);
        String challenge = requestLogin(n);

        Response response = loginVerify(challenge, latestCode(n));

        response.then()
                .statusCode(200)
                .contentType(org.hamcrest.Matchers.anyOf(
                        equalTo("application/json"), equalTo("application/json;charset=UTF-8")))
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(900))
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));
        assertThat(response.path("accessToken").toString()).isNotBlank();
        assertThat(response.path("refreshToken").toString()).isNotBlank();
        Claims payload = jwtPayload(response.path("accessToken").toString());
        assertThat(jwtHeader(response.path("accessToken").toString()).str("alg")).isEqualTo("HS256");
        assertThat(payload.str("sub")).isEqualTo(registrationSub);
        assertThat(payload.list("roles")).containsExactly("AUCTIONEER");
        assertThat(payload.has("city")).isFalse();
        assertThat(payload.num("exp") - payload.num("iat")).isEqualTo(900);
        assertThat(payload.raw()).doesNotContain(n);
    }

    @Test
    @Tag("AC-4")
    void anExtraCityFieldInTheVerifyBodyIsIgnored() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", challenge);
        body.put("code", latestCode(n));
        body.put("city", "Mumbai");

        Response response = postLoginVerify(body);

        response.then().statusCode(200).body("firstName", equalTo("Ravi"));
        assertThat(jwtPayload(response.path("accessToken").toString()).has("city")).isFalse();
    }

    @Test
    @Tag("AC-4")
    void aUserWithoutALastNameGetsNullAtLogin() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", null, n);

        loginVerify(challenge, latestCode(n))
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", nullValue());
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void theLoginAccessTokenIsAcceptedByTheSecurityLayer() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String jwt = loginVerify(challenge, latestCode(n)).path("accessToken");

        // The endpoint behind may answer 200/404 depending on delivered stories; it must not be 401.
        int status = given().auth().oauth2(jwt).get("/api/v1/auctions").statusCode();
        assertThat(status).isNotEqualTo(401);
    }

    // ------------------------------------------------------------------ AC-5

    @Test
    @Tag("AC-5")
    void aSecondLoginOnAnotherPhoneSignsTheFirstPhoneOut() {
        // adapted by FEAT-016 AC-13 (BR-9): one active session per user, the earlier phone is signed out
        String n = freshPhone();
        String first = loginChallengeFor("Ravi", "Kumar", n);
        Response login1 = loginVerify(first, latestCode(n));
        login1.then().statusCode(200);

        sleepMillis(WAIT_MS);
        String second = requestLogin(n);
        Response login2 = loginVerify(second, latestCode(n));

        login2.then().statusCode(200);
        assertThat((String) login2.path("refreshToken")).isNotEqualTo(login1.path("refreshToken"));
        assertThat(jwtPayload(login2.path("accessToken").toString()).str("sub"))
                .isEqualTo(jwtPayload(login1.path("accessToken").toString()).str("sub"));
        refresh(login1.path("refreshToken")).then().statusCode(401).body("errorCode", equalTo("SESSION_REPLACED"));
        refresh(login2.path("refreshToken")).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void threeWrongTriesCountDownThenTheChallengeIsDead() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);
        String wrong = wrongCodeFor(right);

        loginVerify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(2));
        loginVerify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(1));
        loginVerify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(0));

        loginVerify(challenge, right)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void aFourthWrongTryIsOtpExpiredNotInvalidOtp() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String wrong = wrongCodeFor(latestCode(n));
        for (int i = 0; i < 3; i++) {
            loginVerify(challenge, wrong).then().statusCode(401);
        }

        loginVerify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void oneWrongTryThenTheRightCodeSucceeds() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);

        loginVerify(challenge, wrongCodeFor(right))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(2));
        loginVerify(challenge, right).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-7

    @Test
    @Tag("AC-7")
    void crossFlowChallengesAreExpiredAndUseNoTry() {
        String a = freshPhone(); // never registered: its register challenge stays a register challenge
        String b = freshPhone();

        String l = loginChallengeFor("Ravi", "Kumar", b); // login challenge of B
        String codeL = latestCode(b);
        String r = requestCode("Asha", "Rao", a); // register challenge of A
        String codeR = latestCode(a);

        loginVerify(r, codeR)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"))
                .body("requestId", notNullValue());

        verify(r, codeR).then().statusCode(201).body("firstName", equalTo("Asha")); // still works

        postVerify(Map.of("challengeId", l, "code", codeL))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("OTP_EXPIRED"));

        loginVerify(l, codeL).then().statusCode(200).body("firstName", equalTo("Ravi")); // still works
    }

    // ------------------------------------------------------------------ AC-8 (second half)

    @Test
    @Tag("AC-8")
    void aLoginSupersedesTheEarlierLiveRegisterChallenge() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(WAIT_MS);
        String registerChallenge = requestCode("Asha", "Rao", n); // a known number can re-request a register code
        String registerCode = latestCode(n);
        sleepMillis(WAIT_MS);

        Response login = postLogin(Map.of("phone", n));
        login.then().statusCode(202);

        verify(registerChallenge, registerCode)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void theNewestLoginChallengeSupersedesTheEarlierLoginChallenge() {
        String n = freshPhone();
        String first = loginChallengeFor("Ravi", "Kumar", n);
        sleepMillis(WAIT_MS);
        String second = requestLogin(n);
        String newestCode = latestCode(n);

        loginVerify(first, newestCode).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
        loginVerify(second, newestCode).then().statusCode(200);
    }

    // ------------------------------------------------------------------ AC-11

    @ParameterizedTest
    @Tag("AC-11")
    @ValueSource(strings = {"12345", "12a456", "1234567", " 123456", "123456 ", "12 456", "1234.6"})
    void malformedCodeIsRejectedAndUsesNoTry(String badCode) {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", challenge);
        body.put("code", badCode);

        postLoginVerify(body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("code"));

        loginVerify(challenge, right).then().statusCode(200);
    }

    @Test
    @Tag("AC-11")
    void missingCodeIsRejectedAndUsesNoTry() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);

        postLoginVerify(Map.of("challengeId", challenge))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("code"));

        loginVerify(challenge, latestCode(n)).then().statusCode(200);
    }

    @ParameterizedTest
    @Tag("AC-11")
    @ValueSource(strings = {"not-a-uuid", "", "123", "   "})
    void malformedChallengeIdIsRejectedAndUsesNoTry(String badId) {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", badId);
        body.put("code", right);

        postLoginVerify(body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("challengeId"));

        loginVerify(challenge, right).then().statusCode(200);
    }

    @Test
    @Tag("AC-11")
    void missingChallengeIdIsRejected() {
        postLoginVerify(Map.of("code", "123456"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("challengeId"));
    }

    // ------------------------------------------------------------------ AC-12 (replay half)

    @Test
    @Tag("AC-12")
    void aUsedLoginChallengeCannotBeReplayed() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);
        loginVerify(challenge, right).then().statusCode(200);

        loginVerify(challenge, right)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-12")
    @Tag("EDGE")
    void aUsedLoginChallengeWithAWrongCodeIsAlsoOtpExpired() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        loginVerify(challenge, latestCode(n)).then().statusCode(200);

        loginVerify(challenge, wrongCodeFor(latestCode(n)))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("OTP_EXPIRED"));
    }

    // ------------------------------------------------------------------ AC-13

    @Test
    @Tag("AC-13")
    void tenWrongTriesSharedWithRegisterBlockTheNextLogin() {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);

        // 3 + 3 wrong tries on register challenges
        sleepMillis(WAIT_MS);
        String registerChallenge = requestCode("Asha", "Rao", n);
        for (int t = 0; t < 3; t++) {
            verify(registerChallenge, wrongCodeFor(latestCode(n)))
                    .then()
                    .statusCode(401)
                    .body("errorCode", equalTo("INVALID_OTP"));
        }
        sleepMillis(WAIT_MS);
        String registerChallenge2 = requestCode("Asha", "Rao", n);
        for (int t = 0; t < 3; t++) {
            verify(registerChallenge2, wrongCodeFor(latestCode(n)))
                    .then()
                    .statusCode(401)
                    .body("errorCode", equalTo("INVALID_OTP"));
        }

        // 3 + 1 wrong tries on login challenges: 10 in total (the shared budget)
        sleepMillis(WAIT_MS);
        String loginChallenge = requestLogin(n);
        for (int t = 0; t < 3; t++) {
            loginVerify(loginChallenge, wrongCodeFor(latestCode(n)))
                    .then()
                    .statusCode(401)
                    .body("errorCode", equalTo("INVALID_OTP"));
        }
        sleepMillis(WAIT_MS);
        String loginChallenge2 = requestLogin(n);
        loginVerify(loginChallenge2, wrongCodeFor(latestCode(n)))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"));

        // the per-number hourly limit is raised in this context, so this 429 is the wrong-try budget
        sleepMillis(WAIT_MS);
        Response blocked = postLogin(Map.of("phone", n));

        blocked.then()
                .statusCode(429)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_RATE_LIMITED"))
                .body("requestId", notNullValue());
        assertThat(Long.parseLong(blocked.header("Retry-After"))).isGreaterThan(0L);
        int codesIssued = codesFor(n).size();
        assertThat(codesIssued).isEqualTo(5); // no sixth code
    }

    // ------------------------------------------------------------------ AC-15

    @Test
    @Tag("AC-15")
    void upperCaseChallengeIdWithTheRightCodeSucceeds() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);

        loginVerify(challenge.toUpperCase(), latestCode(n))
                .then()
                .statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(900))
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));
    }

    @Test
    @Tag("AC-15")
    void mixedCaseChallengeIdBehavesLikeLowerCaseForWrongCodes() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);

        loginVerify(mixCase(challenge), wrongCodeFor(right))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(2));
        loginVerify(challenge, right).then().statusCode(200);
    }

    @Test
    @Tag("AC-15")
    @Tag("EDGE")
    void upperCaseReplayOfAUsedLoginChallengeIsOtpExpired() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);
        loginVerify(challenge, right).then().statusCode(200);

        loginVerify(challenge.toUpperCase(), right).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    // ------------------------------------------------------------------ AC-17 (malformed / forged header)

    @ParameterizedTest
    @Tag("AC-17")
    @ValueSource(strings = {"abc.def.ghi", "", "not a token"})
    void aMalformedBearerIsIgnoredByLoginAndLoginVerify(String token) {
        assertBearerIgnored("Bearer " + token);
    }

    @Test
    @Tag("AC-17")
    void aNonBearerAuthorizationHeaderIsIgnored() {
        assertBearerIgnored("Basic dXNlcjpwYXNz");
    }

    @Test
    @Tag("AC-17")
    void aTokenSignedWithAnotherKeyIsIgnored() throws Exception {
        assertBearerIgnored("Bearer " + forgedToken("some-other-key-that-is-long-enough-for-hs256-1234567890"));
    }

    @Test
    @Tag("AC-17")
    void aValidTokenOfAnotherUserChangesNothingAndTheSubjectIsTheLoggedInUser() {
        String other = freshPhone();
        String otherJwt = verify(requestCode(other), latestCode(other)).path("accessToken");
        String otherSub = jwtPayload(otherJwt.toString()).str("sub");
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(WAIT_MS);

        String challenge = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + otherJwt)
                .body(Map.of("phone", n))
                .post(LOGIN)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        Response verified = given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + otherJwt)
                .body(Map.of("challengeId", challenge, "code", latestCode(n)))
                .post(LOGIN_VERIFY);

        verified.then().statusCode(200).body("firstName", equalTo("Ravi"));
        assertThat(jwtPayload(verified.path("accessToken").toString()).str("sub")).isNotEqualTo(otherSub);
    }

    private void assertBearerIgnored(String authorization) {
        String n = freshPhone();
        registerUser("Ravi", "Kumar", n).then().statusCode(201);
        sleepMillis(WAIT_MS);

        String challenge = given().contentType(ContentType.JSON)
                .header("Authorization", authorization)
                .body(Map.of("phone", n))
                .post(LOGIN)
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");
        given().contentType(ContentType.JSON)
                .header("Authorization", authorization)
                .body(Map.of("challengeId", challenge, "code", latestCode(n)))
                .post(LOGIN_VERIFY)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Ravi"))
                .body("tokenType", equalTo("Bearer"));
    }

    // ------------------------------------------------------------------ AC-18 (verify half)

    @Test
    @Tag("AC-18")
    void codeAsAJsonNumberIsRejectedAndUsesNoTry() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);

        postLoginVerify(Map.of("challengeId", challenge, "code", Long.parseLong(right)))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("code"));

        loginVerify(challenge, right).then().statusCode(200);
    }

    @Test
    @Tag("AC-18")
    void challengeIdAsAJsonNumberIsRejectedAndUsesNoTry() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);

        postLoginVerify(Map.of("challengeId", 12345, "code", right))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("challengeId"));

        loginVerify(challenge, right).then().statusCode(200);
    }

    @Test
    @Tag("AC-18")
    void bothFieldsWithWrongTypesAreNamedTogether() {
        postLoginVerify(Map.of("challengeId", 12345, "code", 654321))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", org.hamcrest.Matchers.hasItems("challengeId", "code"));
    }

    // ------------------------------------------------------------------ EDGE

    @Test
    @Tag("EDGE")
    void unknownChallengeIsOtpExpired() {
        loginVerify(UUID.randomUUID().toString(), "123456")
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("EDGE")
    void twoConcurrentVerifiesWithTheRightCodeGiveExactlyOneSuccess() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int run = 0; run < 10; run++) {
                String n = freshPhone();
                String challenge = loginChallengeFor("Ravi", "Kumar", n);
                String right = latestCode(n);
                CountDownLatch go = new CountDownLatch(1);
                Callable<Response> task = () -> {
                    go.await();
                    return loginVerify(challenge, right);
                };
                Future<Response> a = pool.submit(task);
                Future<Response> b = pool.submit(task);
                go.countDown();
                List<Response> responses = new ArrayList<>(List.of(a.get(), b.get()));

                long ok = responses.stream().filter(r -> r.statusCode() == 200).count();
                long expired = responses.stream()
                        .filter(r -> r.statusCode() == 401 && "OTP_EXPIRED".equals(r.path("errorCode")))
                        .count();
                assertThat(ok).as("run %d: 200 count", run).isEqualTo(1);
                assertThat(expired).as("run %d: OTP_EXPIRED count", run).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Tag("EDGE")
    void extraUnknownFieldsInLoginVerifyAreIgnored() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", challenge);
        body.put("code", latestCode(n));
        body.put("username", "ravi");
        body.put("password", "x");
        body.put("city", "Hyderabad");

        postLoginVerify(body).then().statusCode(200);
    }

    @Test
    @Tag("EDGE")
    void errorBodiesNeverContainTheCodeOrThePhone() {
        String n = freshPhone();
        String challenge = loginChallengeFor("Ravi", "Kumar", n);
        String right = latestCode(n);

        Response invalidOtp = loginVerify(challenge, wrongCodeFor(right));
        Response expired = loginVerify(UUID.randomUUID().toString(), right);

        assertThat(invalidOtp.asString()).doesNotContain(right).doesNotContain(n);
        assertThat(expired.asString()).doesNotContain(right).doesNotContain(n);
    }

    // ------------------------------------------------------------------ helpers

    private static String mixCase(String uuid) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < uuid.length(); i++) {
            char c = uuid.charAt(i);
            sb.append(i % 2 == 0 ? Character.toUpperCase(c) : c);
        }
        return sb.toString();
    }

    private static String forgedToken(String key) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        long now = System.currentTimeMillis() / 1000;
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = enc.encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"roles\":[\"AUCTIONEER\"],\"iat\":"
                        + now + ",\"exp\":" + (now + 600) + "}")
                .getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return header + "." + payload + "." + sig;
    }
}
