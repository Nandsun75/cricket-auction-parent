package com.cricketauction.team.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Team limits configured under {@code app.auction} (FEAT-003 BR-11).
 */
@ConfigurationProperties("app.auction")
record TeamProperties(@DefaultValue("100") int maxTeams) {

    TeamProperties {
        if (maxTeams < 1) {
            throw new IllegalArgumentException("app.auction.max-teams must be at least 1");
        }
    }
}
