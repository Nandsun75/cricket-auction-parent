package com.cricketauction.bidding.internal;

import com.cricketauction.player.Captaincy;
import com.cricketauction.player.PlayerRole;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/**
 * Player card of a completed auction (FEAT-020 BR-3, BR-4). Never carries the player's phone (BR-6).
 * A retained player (FEAT-027 BR-10, ADR-0027) is SOLD with {@code retained: true}, no bids and an empty history.
 * {@code retained} and {@code captaincy} appear only on a retained player's card, so every other card keeps exactly
 * the FEAT-020 BR-3 keys.
 */
record PlayerCardResponse(
        long playerId,
        String firstName,
        String lastName,
        PlayerRole role,
        String photoUrl,
        Long basePrice,
        long openingPrice,
        String result,
        Long soldPrice,
        SoldTeam soldTeam,
        int bidCount,
        List<HistoryEntry> history,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean retained,
        @JsonInclude(JsonInclude.Include.NON_NULL) Captaincy captaincy) {

    static final String SOLD = "SOLD";
    static final String UNSOLD = "UNSOLD";

    PlayerCardResponse {
        history = history == null ? List.of() : List.copyOf(history);
    }

    /** A card for a player that is not retained. */
    PlayerCardResponse(
            long playerId,
            String firstName,
            String lastName,
            PlayerRole role,
            String photoUrl,
            Long basePrice,
            long openingPrice,
            String result,
            Long soldPrice,
            SoldTeam soldTeam,
            int bidCount,
            List<HistoryEntry> history) {
        this(playerId, firstName, lastName, role, photoUrl, basePrice, openingPrice, result, soldPrice, soldTeam,
                bidCount, history, false, null);
    }

    /** Team that bought the player: same shape as {@code soldTeam} in FEAT-015's results lists. */
    record SoldTeam(long id, String name, String logoUrl) {
    }

    /** Team of a bid in the history: {@code { id, name }} only (BR-4). */
    record BidTeam(long id, String name) {
    }

    /** One history entry; serialized by its concrete record type. */
    sealed interface HistoryEntry permits LotOpened, Bid {
    }

    /** First entry of a sold player's history: the lot was opened at {@code amount} = opening price. */
    record LotOpened(String type, Instant at, long amount) implements HistoryEntry {
        LotOpened(Instant at, long amount) {
            this("LOT_OPENED", at, amount);
        }
    }

    /** One accepted bid of the lot in which the player was sold, in {@code seq} order. */
    record Bid(String type, int seq, BidTeam team, long amount, Instant at) implements HistoryEntry {
        Bid(int seq, BidTeam team, long amount, Instant at) {
            this("BID", seq, team, amount, at);
        }
    }
}
