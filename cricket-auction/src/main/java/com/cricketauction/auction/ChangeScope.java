package com.cricketauction.auction;

/**
 * Write scopes checked by {@link AuctionGuard} (ADR-0015 and rev5/rev6 amendments):
 * <ul>
 *   <li>{@link #AUCTION_SETTINGS}: owner, DRAFT only (else 409 {@code AUCTION_LOCKED}).</li>
 *   <li>{@link #TEAMS}: owner, DRAFT only (else 409 {@code AUCTION_LOCKED}).</li>
 *   <li>{@link #PLAYERS}: owner, DRAFT or LIVE (COMPLETED -> 409 {@code AUCTION_LOCKED}).</li>
 *   <li>{@link #PLAYER_BULK_UPLOAD}: owner, DRAFT only (else 409 {@code AUCTION_LOCKED}).</li>
 *   <li>{@link #TEAM_OWNER_RESPONSE}: FOR SHARE, no auctioneer check, returns {@link AuctionRef} without
 *       throwing {@code AUCTION_LOCKED} so {@code team} can enforce {@code TEAM_NOT_FOUND -> NOT_TEAM_OWNER -> AUCTION_LOCKED}.</li>
 *   <li>{@link #LOTS}: owner, LIVE only (DRAFT or COMPLETED -> 409 {@code AUCTION_NOT_LIVE}).</li>
 *   <li>{@link #RETENTIONS}: owner, DRAFT only (else 409 {@code AUCTION_LOCKED}; FEAT-027, ADR-0027).</li>
 * </ul>
 */
public enum ChangeScope {
    AUCTION_SETTINGS,
    TEAMS,
    PLAYERS,
    PLAYER_BULK_UPLOAD,
    TEAM_OWNER_RESPONSE,
    LOTS,
    RETENTIONS
}
