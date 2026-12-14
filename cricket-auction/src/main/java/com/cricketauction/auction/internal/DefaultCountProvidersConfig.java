package com.cricketauction.auction.internal;

import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamCountProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Fallback stubs for {@link TeamCountProvider} and {@link PlayerCountProvider} until FEAT-003 (team)
 * and FEAT-004 (player) register their real implementations.
 */
@Configuration(proxyBeanMethods = false)
class DefaultCountProvidersConfig {

    @Bean
    @ConditionalOnMissingBean(TeamCountProvider.class)
    TeamCountProvider defaultTeamCountProvider() {
        return auctionId -> 0;
    }

    @Bean
    @ConditionalOnMissingBean(PlayerCountProvider.class)
    PlayerCountProvider defaultPlayerCountProvider() {
        return new PlayerCountProvider() {
            @Override
            public int countAvailablePlayers(long auctionId) {
                return 0;
            }

            @Override
            public boolean isBulkUploadRunning(long auctionId) {
                return false;
            }
        };
    }
}
