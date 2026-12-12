package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** FEAT-013 AC-14 and the second half of AC-21: profile dev with real-sms-enabled=false. */
@Tag("FEAT-013")
@ActiveProfiles(profiles = "dev", inheritProfiles = false)
@TestPropertySource(properties = {"app.sms.provider=twilio-verify", "app.sms.fake.outbox-file="})
class FEAT013DevRealSmsOffFT extends FunctionalTestBase {

    static final String CODE = "246810";
    static final String T1 = "9000030001";
    static final TwilioStub STUB = TwilioStub.start();

    @DynamicPropertySource
    static void devContextWithRealSmsOff(DynamicPropertyRegistry registry) {
        STUB.register(registry);
        registry.add("app.sms.real-sms-enabled", () -> "false");
        registry.add("app.security.otp.test-numbers", () -> T1);
        registry.add("app.security.otp.test-code", () -> CODE);
    }

    @Test
    @Tag("AC-14")
    void registerForANonTestNumberIsRefusedAndNothingIsSent() {
        int before = STUB.everything();
        String n = freshPhone();

        postRegister(registerBody("Ravi", "Kumar", n)).then().statusCode(400).body("errorCode", equalTo("NOT_A_TEST_NUMBER"));

        assertThat(STUB.startsTo(n)).isEmpty();
        assertThat(STUB.otpCalls()).isZero();
        assertThat(STUB.everything()).isEqualTo(before);
    }

    @Test
    @Tag("AC-14")
    void loginForAnUnregisteredNonTestNumberIs400NotTheRegistration404() {
        postLogin(Map.of("phone", freshPhone())).then().statusCode(400).body("errorCode", equalTo("NOT_A_TEST_NUMBER"));
    }

    @Test
    @Tag("AC-14")
    void aTestNumberStillRegistersWithTheFixedCode() {
        verify(postRegister(registerBody("Test", "Number", T1)).then().statusCode(202).extract().path("challengeId"), CODE)
                .then()
                .statusCode(201);

        assertThat(STUB.otpCalls()).isZero();
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void inputValidationComesBeforeTheTestNumberCheck() {
        postRegister(registerBody("Ravi", "Kumar", "12345")).then().statusCode(400).body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    @Tag("AC-21")
    void withRealSmsOffThereIsNoHealthCheckAndTwilioHealthIsUp() {
        sleepMillis(3000); // give a (wrongly) started background check time to arrive
        assertThat(STUB.healthGets()).isEmpty();

        given().get("/actuator/health/twilio").then().statusCode(200).body("status", equalTo("UP"));
    }
}
