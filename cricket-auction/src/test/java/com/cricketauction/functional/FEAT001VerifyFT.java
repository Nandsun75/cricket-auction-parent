package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** FEAT-001: POST /api/v1/auth/register/verify (default configuration, shared context). */
@Tag("FEAT-001")
class FEAT001VerifyFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-5

    @Test
    @Tag("AC-5")
    void rightCodeCreatesTheAccountAndOpensASession() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", "Kumar", phone);

        Response response = verify(challenge, latestCode(phone));

        response.then()
                .statusCode(201)
                .body("tokenType", equalTo("Bearer"))
                .body("accessToken", notNullValue())
                .body("expiresIn", equalTo(900))
                .body("refreshToken", notNullValue())
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));
        assertThat(response.path("accessToken").toString()).isNotBlank();
        assertThat(response.path("refreshToken").toString()).isNotBlank();
        assertThat(response.asString()).doesNotContain(phone);
    }

    @Test
    @Tag("AC-5")
    void accessTokenClaimsAreAsContracted() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", "Kumar", phone);

        Response response = verify(challenge, latestCode(phone));

        String jwt = response.path("accessToken");
        int expiresIn = response.path("expiresIn");
        Claims payload = jwtPayload(jwt);
        assertThat(jwtHeader(jwt).str("alg")).isEqualTo("HS256");
        assertThat(payload.str("sub")).isNotBlank().doesNotContain(phone).doesNotContain("+91");
        assertThat(payload.list("roles")).containsExactly("AUCTIONEER");
        assertThat(payload.str("iss")).isNotBlank();
        assertThat(payload.num("exp") - payload.num("iat")).isEqualTo(expiresIn);
        assertThat(payload.has("city")).isFalse();
        assertThat(payload.raw()).doesNotContain(phone);
    }

    @Test
    @Tag("AC-5")
    void cityInTheVerifyBodyIsIgnored() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", "Kumar", phone);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", challenge);
        body.put("code", latestCode(phone));
        body.put("city", "Hyderabad");

        Response response = postVerify(body);

        response.then().statusCode(201).body("firstName", equalTo("Ravi"));
        assertThat(jwtPayload(response.path("accessToken").toString()).has("city")).isFalse();
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void issuedAccessTokenIsAcceptedByTheSecurityLayer() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", "Kumar", phone);
        String jwt = verify(challenge, latestCode(phone)).path("accessToken");

        // The endpoint behind may answer 200/404 depending on delivered stories; it must not be 401.
        int status = given().auth().oauth2(jwt).get("/api/v1/auctions").statusCode();
        assertThat(status).isNotEqualTo(401);
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void verifyNeedsNoAuthorizationHeaderAndTwoUsersGetDistinctSubjects() {
        String p1 = freshPhone();
        String p2 = freshPhone();
        String sub1 = jwtPayload(verify(requestCode(p1), latestCode(p1)).path("accessToken")).str("sub");
        String sub2 = jwtPayload(verify(requestCode(p2), latestCode(p2)).path("accessToken")).str("sub");
        assertThat(sub1).isNotEqualTo(sub2);
    }

    // ------------------------------------------------------------------ AC-6

    @Test
    @Tag("AC-6")
    void devanagariNameIsTrimmedAndBlankLastNameBecomesNull() {
        String phone = freshPhone();
        String challenge = requestCode("  रवि  ", "   ", phone);

        verify(challenge, latestCode(phone))
                .then()
                .statusCode(201)
                .body("firstName", equalTo("रवि"))
                .body("lastName", nullValue());
    }

    @Test
    @Tag("AC-6")
    void missingLastNameIsReturnedAsNull() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", null, phone);

        verify(challenge, latestCode(phone)).then().statusCode(201).body("lastName", nullValue());
    }

    @Test
    @Tag("AC-6")
    void emptyLastNameIsReturnedAsNull() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", "", phone);

        verify(challenge, latestCode(phone)).then().statusCode(201).body("lastName", nullValue());
    }

    @Test
    @Tag("AC-6")
    void nullLastNameIsReturnedAsNull() {
        String phone = freshPhone();
        Map<String, Object> body = registerBody("Ravi", null, phone);
        body.put("lastName", null);
        String challenge = postRegister(body).then().statusCode(202).extract().path("challengeId");

        verify(challenge, latestCode(phone)).then().statusCode(201).body("lastName", nullValue());
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void paddedLastNameIsStoredTrimmed() {
        String phone = freshPhone();
        String challenge = requestCode("Ravi", "  Kumar  ", phone);

        verify(challenge, latestCode(phone)).then().statusCode(201).body("lastName", equalTo("Kumar"));
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void hundredLetterNamesRoundTrip() {
        String phone = freshPhone();
        String name = "b".repeat(100);
        String challenge = requestCode(name, name, phone);

        verify(challenge, latestCode(phone))
                .then()
                .statusCode(201)
                .body("firstName", equalTo(name))
                .body("lastName", equalTo(name));
    }

    // ------------------------------------------------------------------ AC-8..AC-10

    @Test
    @Tag("AC-8")
    void threeWrongTriesCountDownThenTheChallengeIsDead() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        String wrong = wrongCodeFor(right);

        verify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(2));
        verify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(1));
        verify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP")).body("attemptsLeft", equalTo(0));

        verify(challenge, right)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void aFourthWrongTryIsOtpExpiredNotInvalidOtp() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String wrong = wrongCodeFor(latestCode(phone));
        for (int i = 0; i < 3; i++) {
            verify(challenge, wrong).then().statusCode(401);
        }

        verify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-9")
    void oneWrongTryThenTheRightCodeSucceeds() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);

        verify(challenge, wrongCodeFor(right))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(2));
        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-9")
    @Tag("EDGE")
    void twoWrongTriesThenTheRightCodeSucceedsOnTheThirdTry() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        String wrong = wrongCodeFor(right);

        verify(challenge, wrong).then().statusCode(401).body("attemptsLeft", equalTo(2));
        verify(challenge, wrong).then().statusCode(401).body("attemptsLeft", equalTo(1));
        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-10")
    void aUsedChallengeCannotBeReplayed() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        verify(challenge, right).then().statusCode(201);

        verify(challenge, right).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void aUsedChallengeWithAWrongCodeIsAlsoOtpExpired() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        verify(challenge, right).then().statusCode(201);

        verify(challenge, wrongCodeFor(right)).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
    }

    // ------------------------------------------------------------------ AC-13

    @Test
    @Tag("AC-13")
    void unknownChallengeIsOtpExpired() {
        verify(UUID.randomUUID().toString(), "123456")
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_EXPIRED"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ AC-14

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"12345", "1234567", "12a456", "", " 123456", "123456 ", "12 456", "١٢٣٤٥٦", "1234.6"})
    @NullSource
    void malformedCodeIsRejectedAndUsesNoTry(String badCode) {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", challenge);
        body.put("code", badCode);

        postVerify(body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("code"));

        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-14")
    void missingCodeIsRejectedAndUsesNoTry() {
        String phone = freshPhone();
        String challenge = requestCode(phone);

        postVerify(Map.of("challengeId", challenge))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"));

        verify(challenge, latestCode(phone)).then().statusCode(201);
    }

    @ParameterizedTest
    @Tag("AC-14")
    @ValueSource(strings = {"not-a-uuid", "", "123", "12345678-1234-1234-1234-12345678901g", "   "})
    @NullSource
    void malformedChallengeIdIsRejectedAndUsesNoTry(String badId) {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", badId);
        body.put("code", right);

        postVerify(body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("challengeId"));

        verify(challenge, right).then().statusCode(201);
    }

    @Test
    @Tag("AC-14")
    void missingChallengeIdIsRejected() {
        postVerify(Map.of("code", "123456"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("challengeId"));
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void emptyJsonObjectListsBothFields() {
        postVerify(Map.of())
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", org.hamcrest.Matchers.hasItems("challengeId", "code"));
    }

    // ------------------------------------------------------------------ AC-15

    @Test
    @Tag("AC-15")
    void twoConcurrentVerifiesWithTheRightCodeGiveExactlyOneSuccess() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int run = 0; run < 20; run++) {
                String phone = freshPhone();
                String challenge = requestCode(phone);
                String right = latestCode(phone);
                CountDownLatch go = new CountDownLatch(1);
                Callable<Response> task = () -> {
                    go.await();
                    return verify(challenge, right);
                };
                Future<Response> a = pool.submit(task);
                Future<Response> b = pool.submit(task);
                go.countDown();
                List<Response> responses = new ArrayList<>(List.of(a.get(), b.get()));

                long created = responses.stream().filter(r -> r.statusCode() == 201).count();
                long expired = responses.stream()
                        .filter(r -> r.statusCode() == 401 && "OTP_EXPIRED".equals(r.path("errorCode")))
                        .count();
                assertThat(created).as("run %d: 201 count", run).isEqualTo(1);
                assertThat(expired).as("run %d: OTP_EXPIRED count", run).isEqualTo(1);
                // single account: the number is now known, so a later register + verify is a login (200)
                // (the resend wait still applies in the shared context, so that follow-up is in FEAT001ShortResendFT)
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ EDGE

    @Test
    @Tag("EDGE")
    void codeIsNotReturnedByVerifyErrors() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);

        Response r = verify(challenge, wrongCodeFor(right));

        assertThat(r.asString()).doesNotContain(right).doesNotContain(phone);
    }

    @Test
    @Tag("EDGE")
    void extraUnknownFieldsInVerifyAreIgnored() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        Map<String, Object> body = new HashMap<>();
        body.put("challengeId", challenge);
        body.put("code", latestCode(phone));
        body.put("username", "ravi");
        body.put("password", "x");

        postVerify(body).then().statusCode(201);
    }

    @Test
    @Tag("EDGE")
    void aChallengeBelongsToItsOwnNumberOnly() {
        // two numbers, two challenges: the code of B on the challenge of A is a wrong try, A stays usable.
        String a = freshPhone();
        String b = freshPhone();
        String chA = requestCode(a);
        requestCode(b);
        String codeA = latestCode(a);
        String codeB = latestCode(b);
        if (codeA.equals(codeB)) {
            return; // 1 in a million: indistinguishable, skip
        }

        verify(chA, codeB).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));
        verify(chA, codeA).then().statusCode(201);
    }

    @Test
    @Tag("EDGE")
    void verifyResponseIsJson() {
        given().contentType(ContentType.JSON)
                .body(Map.of("challengeId", UUID.randomUUID().toString(), "code", "123456"))
                .post(VERIFY)
                .then()
                .statusCode(401)
                .body("errorCode", not(equalTo(null)));
    }
}
