package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;

import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-002 AC-21 & AC-28 (delayed DRAFT timing): delay calculation once scheduledStartAt passes,
 * and editing other fields while keeping an already-passed scheduledStartAt unchanged.
 */
@Tag("FEAT-002")
class FEAT002DelayTimingFT extends FunctionalTestBase {

    private static void waitUntilAfter(Instant target) {
        while (!Instant.now().isAfter(target)) {
            sleepMillis(200);
        }
    }

    @Test
    @Tag("AC-21")
    void draftAuctionPastScheduledStartTimeReportsDelayedTrueAndWholeDelaySeconds() {
        String token = registerAuctioneer();
        // 4 s ahead gives creation safe headroom; waiting until scheduled + 3.5 s guarantees >= 3 s delay
        Instant scheduled = Instant.now().plusSeconds(4).truncatedTo(ChronoUnit.SECONDS);
        String id = createAuctionId(token, validCreateBody("Delayed Cup", scheduled));

        waitUntilAfter(scheduled.plusMillis(3500));

        // Both owner and public GET report DRAFT + delayed timing
        for (Response response : new Response[] {getAuction(token, id), getAuction(id)}) {
            response.then()
                    .statusCode(200)
                    .body("status", equalTo("DRAFT"))
                    .body("timing.delayed", equalTo(true))
                    .body("timing.delaySeconds", greaterThanOrEqualTo(3));

            Instant reportedScheduled = Instant.parse(response.path("timing.scheduledStartAt"));
            Instant reportedServerTime = Instant.parse(response.path("timing.serverTime"));
            long reportedDelay = ((Number) response.path("timing.delaySeconds")).longValue();
            long expectedWholeSeconds = Duration.between(reportedScheduled, reportedServerTime).getSeconds();

            assertThat(reportedScheduled).isEqualTo(scheduled);
            assertThat(reportedDelay).isEqualTo(expectedWholeSeconds);
        }
    }

    @Test
    @Tag("AC-28")
    void passedScheduledStartTimeMayBeSentUnchangedDuringEditWhileChangingToAnotherPastTimeIsRejected() {
        String token = registerAuctioneer();
        Instant scheduled = Instant.now().plusSeconds(4).truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> initial = validCreateBody("Delayed Editable Cup", scheduled);
        String id = createAuctionId(token, initial);

        waitUntilAfter(scheduled.plusMillis(1500));

        // Keeping the exact same passed scheduledStartAt while editing name -> 200 and delayed = true
        Map<String, Object> keepSamePast = editBody(initial, 0);
        keepSamePast.put("name", "Delayed Renamed Cup");
        putAuction(token, id, keepSamePast)
                .then()
                .statusCode(200)
                .body("name", equalTo("Delayed Renamed Cup"))
                .body("version", equalTo(1))
                .body("timing.delayed", equalTo(true))
                .body("timing.delaySeconds", greaterThanOrEqualTo(1));

        // Same instant expressed with +05:30 offset is also unchanged (BR-7: "the sent instant differs")
        Map<String, Object> sameInstantDifferentOffset = editBody(initial, 1);
        sameInstantDifferentOffset.put("name", "Delayed Renamed Again");
        sameInstantDifferentOffset.put("scheduledStartAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME
                .format(scheduled.atOffset(ZoneOffset.ofHoursMinutes(5, 30))));
        putAuction(token, id, sameInstantDifferentOffset)
                .then()
                .statusCode(200)
                .body("name", equalTo("Delayed Renamed Again"))
                .body("version", equalTo(2))
                .body("timing.delayed", equalTo(true));

        // Changing to a DIFFERENT past instant -> 400 START_TIME_NOT_IN_FUTURE, nothing changes
        Map<String, Object> differentPast = editBody(initial, 2);
        differentPast.put("scheduledStartAt", scheduled.minusSeconds(60).toString());
        putAuction(token, id, differentPast)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("START_TIME_NOT_IN_FUTURE"))
                .body("fieldErrors[*].field", hasItem("scheduledStartAt"));

        getAuction(token, id)
                .then()
                .statusCode(200)
                .body("name", equalTo("Delayed Renamed Again"))
                .body("version", equalTo(2));
    }
}
