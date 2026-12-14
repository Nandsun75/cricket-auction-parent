package com.cricketauction.team;

/**
 * Read-only projection of a team exposed by {@link TeamDirectory} to other modules
 * ({@code bidding}, {@code player}) without leaking {@code team_team} internals (FEAT-003 BR-13, ADR-0023).
 */
public record TeamSummary(
        long id,
        String name,
        String logoUrl,
        long ownerUserId,
        OwnerStatus ownerStatus) {
}
