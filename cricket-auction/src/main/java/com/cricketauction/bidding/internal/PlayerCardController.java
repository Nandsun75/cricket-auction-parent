package com.cricketauction.bidding.internal;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public player card with bid history for a completed auction (FEAT-020, ADR-0017).
 */
@RestController
@RequestMapping("/api/v1/auctions/{id}/results/players")
class PlayerCardController {

    private final PlayerCardService cards;

    PlayerCardController(PlayerCardService cards) {
        this.cards = cards;
    }

    /**
     * {@code playerId} is taken as a {@code String} so that non-numeric or non-positive values
     * answer 404 {@code PLAYER_NOT_FOUND} after the auction checks (FEAT-020 BR-1, BR-7), not Spring's 400.
     */
    @GetMapping("/{playerId}")
    @Operation(summary = "Player card with bid history of a completed auction (public; bearer token optional)")
    PlayerCardResponse card(@PathVariable String id, @PathVariable String playerId) {
        return cards.card(id, playerId);
    }
}
