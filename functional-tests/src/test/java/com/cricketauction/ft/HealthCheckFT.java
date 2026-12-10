package com.cricketauction.ft;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("platform")
class HealthCheckFT extends FunctionalTestBase {

    @Test
    void applicationIsUp() {
        given().get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
    }
}
