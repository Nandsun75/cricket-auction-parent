package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Day-0 platform checks (no story). Story tests are named after the story, e.g. FEAT001AuthFT. */
@Tag("platform")
@ExtendWith(OutputCaptureExtension.class)
class PlatformFT extends FunctionalTestBase {

    @Test
    void healthIsUp() {
        given().get("/actuator/health").then().statusCode(200).body("status", equalTo("UP"));
    }

    @Test
    void protectedApiNeedsBearerTokenAndAnswersWithProblemDetails() {
        given().header("X-Request-Id", "ft-platform-1")
            .get("/api/v1/auctions")
            .then()
            .statusCode(401)
            .header("X-Request-Id", "ft-platform-1")
            .contentType("application/problem+json")
            .body("errorCode", equalTo("UNAUTHENTICATED"))
            .body("requestId", equalTo("ft-platform-1"));
    }

    @Test
    void eachApiRequestWritesExactlyOneFinalLog(CapturedOutput output) {
        given().header("X-Request-Id", "ft-platform-2").get("/api/v1/auctions").then().statusCode(401);
        long finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains("\"logType\":\"final_log\"") && l.contains("ft-platform-2"))
                .count();
        assertThat(finalLogs).isEqualTo(1);
    }

    @Test
    void prometheusMetricsAreExposed() {
        String metrics = given().get("/actuator/prometheus").then().statusCode(200).extract().asString();
        assertThat(metrics).contains("http_server_requests_seconds");
    }
}
