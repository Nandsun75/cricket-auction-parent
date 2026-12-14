package com.cricketauction.player.internal;

import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.ParticipationProvider;
import com.cricketauction.auction.ParticipationRole;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reports the auctions where a user is a linked player, in every auction status, so a link made before the
 * auction completed stays in the user's list (FEAT-021 BR-5, ADR-0023).
 */
@Component
class PlayerParticipationProvider implements ParticipationProvider {

    private final PlayerRepository repository;

    PlayerParticipationProvider(PlayerRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuctionParticipation> participations(long userId) {
        return repository.findAuctionIdsByUserId(userId).stream()
                .map(auctionId -> new AuctionParticipation(auctionId, ParticipationRole.PLAYER, null))
                .toList();
    }
}
