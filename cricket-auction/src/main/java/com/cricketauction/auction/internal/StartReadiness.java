package com.cricketauction.auction.internal;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * {@code startReadiness} of a DRAFT auction on {@code GET /api/v1/auctions/{id}} (FEAT-017 BR-10).
 *
 * @param teams            registered teams T
 * @param players          players of the auction that are not SOLD (P)
 * @param minPlayersToStart R = (T − 1) × M + m, or M + m with fewer than 2 teams (E1-Q25), less the retained
 *                         players (FEAT-027 BR-8), never below 0
 * @param eligible         T ≥ 2, P ≥ R and no owner pending or declined
 * @param retainedPlayers  players retained before the auction (FEAT-027, ADR-0027); already SOLD, so not in P;
 *                         left out of the JSON when 0 so the FEAT-017 shape is unchanged without retentions
 */
record StartReadiness(
        int teams,
        int players,
        int minPlayersToStart,
        int ownersAccepted,
        int ownersPending,
        int ownersRejected,
        boolean eligible,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) int retainedPlayers) {

    /** Readiness without retained players. */
    StartReadiness(
            int teams,
            int players,
            int minPlayersToStart,
            int ownersAccepted,
            int ownersPending,
            int ownersRejected,
            boolean eligible) {
        this(teams, players, minPlayersToStart, ownersAccepted, ownersPending, ownersRejected, eligible, 0);
    }
}
