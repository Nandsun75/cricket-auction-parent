package com.cricketauction.player;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** FEAT-036 BR-1 to BR-3: the shown tag is derived from the retained flag and the stored badge. */
class CaptaincyTest {

    @Test
    void aRetainedPlayerWithoutBadgeShowsRetained() {
        assertThat(Captaincy.shown(true, null)).isEqualTo(Captaincy.RETAINED);
    }

    @Test
    void captainAndViceCaptainKeepTheirBadge() {
        assertThat(Captaincy.shown(true, Captaincy.CAPTAIN)).isEqualTo(Captaincy.CAPTAIN);
        assertThat(Captaincy.shown(true, Captaincy.VICE_CAPTAIN)).isEqualTo(Captaincy.VICE_CAPTAIN);
    }

    @Test
    void aPlayerThatIsNotRetainedShowsNoTag() {
        assertThat(Captaincy.shown(false, null)).isNull();
    }
}
