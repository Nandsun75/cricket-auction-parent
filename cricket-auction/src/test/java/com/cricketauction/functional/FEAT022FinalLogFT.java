package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * FEAT-022 BR-6 (logging): the looked-up phone number is never logged (masked in final_log like every
 * phone), and FinalLog.event("auth", "user.lookup") is emitted with found=true on 200 and found=false on 404.
 */
@Tag("FEAT-022")
@ExtendWith(OutputCaptureExtension.class)
class FEAT022FinalLogFT extends FunctionalTestBase {

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void finalLogMasksPhoneAndRecordsFoundTrueOn200(CapturedOutput output) {
        String phoneR = freshPhone();
        registerUser("Ravi", "Kumar", phoneR).then().statusCode(201);
        String callerToken = registerUser("Asha", "Rao", freshPhone()).path("accessToken");
        String requestId = requestIdWithDigitRun();

        given().auth()
                .oauth2(callerToken)
                .header("X-Request-Id", requestId)
                .queryParam("phone", phoneR)
                .get(USER_LOOKUP)
                .then()
                .statusCode(200);

        List<String> lines = awaitFinalLogLines(output, requestId);
        assertThat(lines).as("exactly one final_log for %s", requestId).hasSize(1);
        String line = lines.get(0);
        assertThat(line).contains(requestId);
        assertThat(line).doesNotContain(phoneR);
        assertThat(line).contains("user.lookup");
        assertThat(line).matches("(?s).*found[\"=: ]+true.*");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void finalLogMasksPhoneAndRecordsFoundFalseOn404(CapturedOutput output) {
        String phoneU = freshPhone();
        String callerToken = registerUser("Asha", "Rao", freshPhone()).path("accessToken");
        String requestId = requestIdWithDigitRun();

        given().auth()
                .oauth2(callerToken)
                .header("X-Request-Id", requestId)
                .queryParam("phone", phoneU)
                .get(USER_LOOKUP)
                .then()
                .statusCode(404);

        List<String> lines = awaitFinalLogLines(output, requestId);
        assertThat(lines).as("exactly one final_log for %s", requestId).hasSize(1);
        String line = lines.get(0);
        assertThat(line).contains(requestId);
        assertThat(line).doesNotContain(phoneU);
        assertThat(line).contains("user.lookup");
        assertThat(line).matches("(?s).*found[\"=: ]+false.*");
    }

    @Test
    @Tag("BR-6")
    @Tag("EDGE")
    void finalLogMasksPhoneEvenOnUnauthenticatedLookup(CapturedOutput output) {
        String phone = freshPhone();
        String requestId = requestIdWithDigitRun();

        given().header("X-Request-Id", requestId)
                .queryParam("phone", phone)
                .get(USER_LOOKUP)
                .then()
                .statusCode(401);

        List<String> lines = awaitFinalLogLines(output, requestId);
        assertThat(lines).as("exactly one final_log for %s", requestId).hasSize(1);
        String line = lines.get(0);
        assertThat(line).contains(requestId);
        assertThat(line).doesNotContain(phone);
    }

    private static List<String> awaitFinalLogLines(CapturedOutput output, String requestId) {
        for (int attempt = 0; attempt < 30; attempt++) {
            List<String> matches = Arrays.stream(output.getOut().split("\\R"))
                    .filter(l -> l.contains("\"logType\":\"final_log\"") && l.contains(requestId))
                    .toList();
            if (!matches.isEmpty()) {
                return matches;
            }
            sleepMillis(100);
        }
        return List.of();
    }

    private static String requestIdWithDigitRun() {
        for (int i = 0; i < 100; i++) {
            String id = UUID.randomUUID().toString();
            if (id.matches(".*[0-9]{3}.*")) {
                return id;
            }
        }
        return "123e4567-e89b-12d3-a456-426614174000";
    }
}
