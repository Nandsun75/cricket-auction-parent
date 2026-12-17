package com.cricketauction.player.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Auction player-pool cap settings (FEAT-004 BR-7a). */
@ConfigurationProperties("app.auction")
record PlayerProperties(@DefaultValue("1000") int maxPlayers) {

    PlayerProperties {
        if (maxPlayers <= 0) {
            maxPlayers = 1000;
        }
    }
}
