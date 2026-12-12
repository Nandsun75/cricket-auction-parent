package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.restassured.http.ContentType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * DEF-5 verification (FEAT-001 BR-13, log masking): the final_log line for a register call shows the
 * challengeId and requestId UUIDs unchanged while the phone number is masked. The defect was that the
 * phone masking also replaced digit runs inside those UUIDs. The log is captured with an in-memory
 * appender on the root logger, so the test sees exactly what the application hands to the logger.
 */
@Tag("FEAT-001")
class FEAT001FinalLogMaskingFT extends FunctionalTestBase {

    @Test
    @Tag("DEF-5")
    void finalLogMasksThePhoneAndKeepsTheUuids() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.setContext(context);
        appender.start();
        // the final_log logger may be non-additive, so attach to every logger
        List<Logger> attached = new ArrayList<>(context.getLoggerList());
        for (Logger l : attached) {
            l.addAppender(appender);
        }
        try {
            String phone = freshPhone();
            String requestId = requestIdWithADigitRun();

            String challengeId = given().contentType(ContentType.JSON)
                    .header("X-Request-Id", requestId)
                    .body(registerBody("Ravi", "Kumar", phone))
                    .post(REGISTER)
                    .then()
                    .statusCode(202)
                    .extract()
                    .path("challengeId");

            List<String> lines = finalLogLinesFor(appender, requestId);
            assertThat(lines)
                    .as("final_log line for requestId %s; captured %d events; loggers %s", requestId,
                            appender.list.size(),
                            appender.list.stream().map(ILoggingEvent::getLoggerName).distinct().limit(15).toList())
                    .isNotEmpty();

            String line = String.join("\n", lines);
            assertThat(line).contains("final_log");
            assertThat(line).contains(requestId); // the requestId UUID stays traceable
            assertThat(line).contains(challengeId); // the challengeId UUID stays traceable
            assertThat(line).doesNotContain(phone); // the phone is masked
            assertThat(line).contains("***"); // the mask itself is visible
        } finally {
            for (Logger l : attached) {
                l.detachAppender(appender);
            }
        }
    }

    /** A request id whose UUID contains a run of digits - the shape the old masking used to destroy. */
    private static String requestIdWithADigitRun() {
        for (int i = 0; i < 100; i++) {
            String id = UUID.randomUUID().toString();
            if (id.matches(".*[0-9]{3}.*")) {
                return id;
            }
        }
        return "123e4567-e89b-12d3-a456-426614174000";
    }

    /** Polls the captured events for the final_log line of the given requestId (the filter may log late). */
    private static List<String> finalLogLinesFor(ListAppender<ILoggingEvent> appender, String requestId) {
        for (int attempt = 0; attempt < 50; attempt++) {
            for (ILoggingEvent event : new ArrayList<>(appender.list)) {
                String text = textOf(event);
                if (text.contains(requestId) && text.contains("final_log")) {
                    return List.of(text);
                }
            }
            sleepMillis(100);
        }
        return List.of();
    }

    private static String textOf(ILoggingEvent event) {
        String message = event.getFormattedMessage() + " " + event.getLoggerName() + " "
                + event.getMDCPropertyMap() + " " + event.getKeyValuePairs() + " " + event.getMarkerList();
        Object[] args = event.getArgumentArray();
        return args == null ? message : message + " " + Arrays.toString(args);
    }
}
