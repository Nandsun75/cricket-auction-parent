package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Two FEAT-012 gaps noted by the BA, run with the Twilio adapter: /refresh never calls Twilio, and an expired
 * refresh token sent to /logout is refused like on /refresh (inactivity lifetime shortened to 3 s).
 */
@Tag("FEAT-013")
@TestPropertySource(properties = "app.sms.provider=twilio-verify")
class FEAT013Feat012GapsFT extends FunctionalTestBase {

    static final TwilioStub STUB = TwilioStub.start();

    @DynamicPropertySource
    static void shortInactivity(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add("app.security.refresh.inactivity-lifetime", () -> "3s");
    }

    @Test
    @Tag("FEAT-012")
    @Tag("EDGE")
    void refreshNeverCallsTwilio() {
        String n = freshPhone();
        Response registration = registerWithStubbedOtp("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        int before = STUB.everything();

        refresh(registration.path("refreshToken")).then().statusCode(200);

        assertThat(STUB.everything()).isEqualTo(before);
    }

    @Test
    @Tag("FEAT-012")
    @Tag("EDGE")
    void anExpiredRefreshTokenOnLogoutIsRefusedAndTwilioIsNotCalled() {
        String n = freshPhone();
        Response registration = registerWithStubbedOtp("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String access = registration.path("accessToken");
        String refresh = registration.path("refreshToken");
        sleepMillis(4500);
        int before = STUB.everything();

        logout(access, refresh)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));

        refresh(refresh).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
        assertThat(STUB.everything()).isEqualTo(before);
    }
}
