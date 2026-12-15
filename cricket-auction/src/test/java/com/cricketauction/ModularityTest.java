package com.cricketauction;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserRegistered;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.bidding.LiveEventPublisher;
import com.cricketauction.player.PlayerMadeAvailable;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.PurseCheckFailedException;
import com.cricketauction.team.TeamDirectory;
import com.cricketauction.team.TeamPurse;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamPurses;
import com.cricketauction.team.TeamSummary;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;

/**
 * Fails the build when a module uses another module's internals (anything outside its top-level
 * package) or when modules depend on each other in a cycle.
 */
class ModularityTest {

    private final ApplicationModules modules = ApplicationModules.of(CricketAuctionApplication.class);

    @Test
    void moduleBoundariesAreRespected() {
        modules.verify();
    }

    @Test
    void authExposesUserDirectoryAndEventWithoutDependingOnTeamOrPlayer() {
        ApplicationModule auth = modules.getModuleByName("auth").orElseThrow();
        assertThat(auth.isExposed(UserDirectory.class)).isTrue();
        assertThat(auth.isExposed(UserSummary.class)).isTrue();
        assertThat(auth.isExposed(UserRegistered.class)).isTrue();
        assertThat(auth.getDirectDependencies(modules).uniqueModules())
                .extracting(m -> m.getIdentifier().toString())
                .doesNotContain("team", "player", "auction", "bidding", "media");
    }

    @Test
    void teamExposesTeamDirectoryAndOwnerStatusWithoutCycles() {
        ApplicationModule team = modules.getModuleByName("team").orElseThrow();
        assertThat(team.isExposed(TeamDirectory.class)).isTrue();
        assertThat(team.isExposed(TeamSummary.class)).isTrue();
        assertThat(team.isExposed(OwnerStatus.class)).isTrue();
        assertThat(team.isExposed(TeamPurses.class)).isTrue();
        assertThat(team.isExposed(TeamPurse.class)).isTrue();
        assertThat(team.isExposed(TeamPurseSummary.class)).isTrue();
        assertThat(team.isExposed(PurseCheckFailedException.class)).isTrue();
        assertThat(team.getDirectDependencies(modules).uniqueModules())
                .extracting(m -> m.getIdentifier().toString())
                .contains("auction", "auth", "media")
                .doesNotContain("player", "bidding");
    }

    @Test
    void biddingExposesLiveEventPublisherWithoutCycles() {
        ApplicationModule bidding = modules.getModuleByName("bidding").orElseThrow();
        assertThat(bidding.isExposed(LiveEventPublisher.class)).isTrue();
    }

    @Test
    void playerExposesPlayerMadeAvailableEvent() {
        ApplicationModule player = modules.getModuleByName("player").orElseThrow();
        assertThat(player.isExposed(PlayerMadeAvailable.class)).isTrue();
    }
}
