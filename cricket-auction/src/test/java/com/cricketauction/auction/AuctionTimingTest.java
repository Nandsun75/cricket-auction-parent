package com.cricketauction.auction;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class AuctionTimingTest {

    private static final Instant SCHEDULED = Instant.parse("2027-01-20T13:30:00Z");

    @Test
    void draftBeforeOrAtScheduledTimeIsNotDelayed() {
        Instant before = SCHEDULED.minusSeconds(120);
        AuctionTiming timing = AuctionTiming.of(AuctionStatus.DRAFT, SCHEDULED, null, null, before);
        assertThat(timing).isEqualTo(new AuctionTiming.Draft(SCHEDULED, before, false, 0L));

        AuctionTiming exact = AuctionTiming.of(AuctionStatus.DRAFT, SCHEDULED, null, null, SCHEDULED);
        assertThat(exact).isEqualTo(new AuctionTiming.Draft(SCHEDULED, SCHEDULED, false, 0L));
    }

    @Test
    void draftAfterScheduledTimeRoundsDelaySecondsDown() {
        Instant now = SCHEDULED.plusSeconds(45).plusMillis(999);
        AuctionTiming timing = AuctionTiming.of(AuctionStatus.DRAFT, SCHEDULED, null, null, now);
        assertThat(timing).isEqualTo(new AuctionTiming.Draft(SCHEDULED, now, true, 45L));
    }

    @Test
    void liveAndCompletedReturnExpectedTimingVariants() {
        Instant started = SCHEDULED.plusSeconds(60);
        Instant completed = started.plusSeconds(3600);
        Instant now = completed.plusSeconds(10);

        assertThat(AuctionTiming.of(AuctionStatus.LIVE, SCHEDULED, started, null, now))
                .isEqualTo(new AuctionTiming.Live(SCHEDULED, started));
        assertThat(AuctionTiming.of(AuctionStatus.COMPLETED, SCHEDULED, started, completed, now))
                .isEqualTo(new AuctionTiming.Completed(SCHEDULED, started, completed));
    }
}
