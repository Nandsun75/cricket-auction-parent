package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** FEAT-012 AC-7: the 90-day inactivity lifetime, shortened to 5 s (sliding on every refresh). */
@Tag("FEAT-012")
class FEAT012InactivityFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortInactivity(DynamicPropertyRegistry registry) {
        registry.add("app.security.refresh.inactivity-lifetime", () -> "5s");
    }

    @Test
    @Tag("AC-7")
    void everyRefreshStartsAFreshLifetime() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");

        sleepMillis(3000); // inside the 5 s lifetime
        String r2 = refresh(r1).then().statusCode(200).extract().path("refreshToken");

        sleepMillis(3000); // more than 5 s after the verify, but a fresh 5 s since the last refresh
        String r3 = refresh(r2).then().statusCode(200).extract().path("refreshToken");

        sleepMillis(6000); // unused for longer than the lifetime
        refresh(r3).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
    }

    @Test
    @Tag("AC-7")
    @Tag("EDGE")
    void aTokenUnusedForLongerThanTheLifetimeIsExpired() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r1 = registration.path("refreshToken");

        sleepMillis(6000);

        refresh(r1).then().statusCode(401).body("errorCode", equalTo("INVALID_REFRESH_TOKEN"));
    }
}
