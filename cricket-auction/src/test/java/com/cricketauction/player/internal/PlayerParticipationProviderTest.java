package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.ParticipationRole;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PlayerParticipationProviderTest {

    @Mock
    PlayerRepository repository;

    @Test
    void reportsEveryAuctionWithALinkedPlayerAsPlayerWithoutTeam() {
        when(repository.findAuctionIdsByUserId(77L)).thenReturn(List.of(3L, 9L));

        assertThat(new PlayerParticipationProvider(repository).participations(77L)).containsExactly(
                new AuctionParticipation(3L, ParticipationRole.PLAYER, null),
                new AuctionParticipation(9L, ParticipationRole.PLAYER, null));
    }

    @Test
    void userWithoutLinkedPlayersTakesPartInNothing() {
        when(repository.findAuctionIdsByUserId(78L)).thenReturn(List.of());

        assertThat(new PlayerParticipationProvider(repository).participations(78L)).isEmpty();
    }
}
