package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-001 scenarios that need a short resend wait (own Spring context, resend-wait = 200 ms); every other value
 * keeps its default. Per-number hourly/daily limits are the defaults (5 / 10).
 */
@Tag("FEAT-001")
class FEAT001ShortResendFT extends FunctionalTestBase {

    private static final long WAIT_MS = 400;

    @DynamicPropertySource
    static void shortResend(DynamicPropertyRegistry registry) {
        registry.add("app.security.otp.resend-wait", () -> "200ms");
    }

    private static Response again(String phone) {
        sleepMillis(WAIT_MS);
        return postRegister(registerBody("Ravi", "Kumar", phone));
    }

    // ------------------------------------------------------------------ AC-4 / AC-7

    @Test
    @Tag("AC-4")
    void knownNumberGetsACodeLikeANewOne() {
        String phone = freshPhone();
        verify(requestCode("Ravi", "Kumar", phone), latestCode(phone)).then().statusCode(201);
        sleepMillis(WAIT_MS);

        Response response = postRegister(registerBody("Asha", "Rao", phone));

        response.then()
                .statusCode(202)
                .body("expiresIn", equalTo(300))
                .body("resendAfter", notNullValue())
                .body("challengeId", notNullValue());
        assertThat(codesFor(phone)).hasSize(2);
    }

    @Test
    @Tag("AC-7")
    void knownNumberVerifyIsALoginThatKeepsTheStoredNamesAndTheSameSubject() {
        String phone = freshPhone();
        Response first = verify(requestCode("Ravi", "Kumar", phone), latestCode(phone));
        first.then().statusCode(201);
        String sub1 = jwtPayload(first.path("accessToken")).str("sub");
        sleepMillis(WAIT_MS);
        String challenge = postRegister(registerBody("Asha", "Rao", phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");

        Response second = verify(challenge, latestCode(phone));

        second.then()
                .statusCode(200)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"))
                .body("tokenType", equalTo("Bearer"))
                .body("accessToken", notNullValue())
                .body("refreshToken", notNullValue());
        assertThat(jwtPayload(second.path("accessToken")).str("sub")).isEqualTo(sub1);
        assertThat((String) second.path("refreshToken")).isNotEqualTo(first.path("refreshToken"));
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void aKnownNumberWithNoLastNameKeepsTheStoredNullLastName() {
        String phone = freshPhone();
        verify(requestCode("Ravi", null, phone), latestCode(phone)).then().statusCode(201);
        sleepMillis(WAIT_MS);
        String challenge = postRegister(registerBody("Asha", "Rao", phone))
                .then()
                .statusCode(202)
                .extract()
                .path("challengeId");

        verify(challenge, latestCode(phone))
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", org.hamcrest.Matchers.nullValue());
    }

    // ------------------------------------------------------------------ AC-11

    @Test
    @Tag("AC-11")
    void newCodeSupersedesTheEarlierChallenge() {
        String phone = freshPhone();
        String c1 = requestCode(phone);
        String code1 = latestCode(phone);
        sleepMillis(WAIT_MS);
        String c2 = requestCode(phone);
        assertThat(codesFor(phone)).hasSize(2);
        String code2 = latestCode(phone);

        verify(c1, code1).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
        verify(c1, code2).then().statusCode(401).body("errorCode", equalTo("OTP_EXPIRED"));
        if (!code1.equals(code2)) {
            verify(c2, code1)
                    .then()
                    .statusCode(401)
                    .body("errorCode", equalTo("INVALID_OTP"))
                    .body("attemptsLeft", equalTo(2));
        }
        verify(c2, code2).then().statusCode(201);
    }

    // ------------------------------------------------------------------ AC-15 tail

    @Test
    @Tag("AC-15")
    void numberKeepsOneAccountAfterTheRaceAndALaterLoginGives200() throws Exception {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        String right = latestCode(phone);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var go = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Response> task = () -> {
                go.await();
                return verify(challenge, right);
            };
            var a = pool.submit(task);
            var b = pool.submit(task);
            go.countDown();
            Response ra = a.get();
            Response rb = b.get();
            assertThat(java.util.stream.Stream.of(ra, rb).filter(r -> r.statusCode() == 201).count())
                    .isEqualTo(1);
            String sub = jwtPayload(
                            (ra.statusCode() == 201 ? ra : rb).path("accessToken").toString())
                    .str("sub");

            sleepMillis(WAIT_MS);
            String c2 = requestCode(phone);
            Response login = verify(c2, latestCode(phone));
            login.then().statusCode(200);
            assertThat(jwtPayload(login.path("accessToken")).str("sub")).isEqualTo(sub);
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ AC-16

    @Test
    @Tag("AC-16")
    void afterTheResendWaitANewRequestGives202() {
        String phone = freshPhone();
        requestCode(phone);

        again(phone).then().statusCode(202);
        assertThat(codesFor(phone)).hasSize(2);
    }

    // ------------------------------------------------------------------ AC-17 (hourly)

    @Test
    @Tag("AC-17")
    void sixthCodeWithinTheHourIsRateLimitedButAnotherNumberIsNot() {
        String phone = freshPhone();
        requestCode(phone);
        for (int i = 2; i <= 5; i++) {
            again(phone).then().statusCode(202);
        }
        assertThat(codesFor(phone)).hasSize(5);

        Response sixth = again(phone);

        sixth.then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED")).header("Retry-After", notNullValue());
        long retryAfter = Long.parseLong(sixth.header("Retry-After"));
        assertThat(retryAfter).isBetween(1L, 3600L);
        assertThat(codesFor(phone)).hasSize(5);
        requestCode(freshPhone());
    }

    // ------------------------------------------------------------------ AC-18

    @Test
    @Tag("AC-18")
    void wrongTryBudgetLimitsTheNextCodeToOneTryAndThenBlocks() {
        String phone = freshPhone();
        for (int code = 1; code <= 3; code++) {
            String challenge = code == 1 ? requestCode(phone) : againChallenge(phone);
            String wrong = wrongCodeFor(latestCode(phone));
            for (int t = 0; t < 3; t++) {
                verify(challenge, wrong).then().statusCode(401).body("errorCode", equalTo("INVALID_OTP"));
            }
        }
        String fourth = againChallenge(phone);
        String right4 = latestCode(phone);

        verify(fourth, wrongCodeFor(right4))
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("INVALID_OTP"))
                .body("attemptsLeft", equalTo(0));

        Response fifth = again(phone);
        fifth.then().statusCode(429).body("errorCode", equalTo("OTP_RATE_LIMITED"));
        assertThat(Long.parseLong(fifth.header("Retry-After"))).isGreaterThan(0L);
    }

    @Test
    @Tag("AC-18")
    void rightCodeOnTheFourthChallengeStillSucceedsWithOneTryAllowed() {
        String phone = freshPhone();
        for (int code = 1; code <= 3; code++) {
            String challenge = code == 1 ? requestCode(phone) : againChallenge(phone);
            String wrong = wrongCodeFor(latestCode(phone));
            for (int t = 0; t < 3; t++) {
                verify(challenge, wrong).then().statusCode(401);
            }
        }
        String fourth = againChallenge(phone);

        verify(fourth, latestCode(phone)).then().statusCode(201);
    }

    private static String againChallenge(String phone) {
        return again(phone).then().statusCode(202).extract().path("challengeId");
    }
}
