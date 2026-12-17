package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** FEAT-001 limits with the default configuration (shared context): resend wait of 30 s. */
@Tag("FEAT-001")
class FEAT001LimitsFT extends FunctionalTestBase {

    @Test
    @Tag("AC-16")
    void secondRequestWithinThirtySecondsIsRateLimited() {
        String phone = freshPhone();
        requestCode(phone);

        Response again = postRegister(registerBody("Ravi", "Kumar", phone));

        again.then()
                .statusCode(429)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("OTP_RATE_LIMITED"))
                .body("requestId", notNullValue())
                .header("Retry-After", notNullValue());
        assertThat(Long.parseLong(again.header("Retry-After"))).isBetween(1L, 30L);
        assertThat(codesFor(phone)).hasSize(1);
    }

    @Test
    @Tag("AC-16")
    void resendWaitIsPerNumberNotGlobal() {
        String phone = freshPhone();
        requestCode(phone);
        postRegister(registerBody("Ravi", "Kumar", phone)).then().statusCode(429);

        postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(202);
    }

    @Test
    @Tag("AC-16")
    @Tag("EDGE")
    void rateLimitedRequestLeavesTheFirstChallengeUsable() {
        String phone = freshPhone();
        String challenge = requestCode(phone);
        postRegister(registerBody("Ravi", "Kumar", phone)).then().statusCode(429);

        verify(challenge, latestCode(phone)).then().statusCode(201);
    }

    @Test
    @Tag("AC-16")
    @Tag("EDGE")
    void rateLimitBodyNeverContainsThePhoneOrTheCode() {
        String phone = freshPhone();
        requestCode(phone);

        Response again = postRegister(registerBody("Ravi", "Kumar", phone));

        assertThat(again.asString()).doesNotContain(phone).doesNotContain(latestCode(phone));
    }

    @Test
    @Tag("AC-16")
    @Tag("EDGE")
    void invalidRequestsAreNotCountedAgainstTheResendWait() {
        String phone = freshPhone();
        postRegister(registerBody("Sai Kiran", "Kumar", phone)).then().statusCode(400);

        postRegister(registerBody("Ravi", "Kumar", phone)).then().statusCode(202);
    }
}
