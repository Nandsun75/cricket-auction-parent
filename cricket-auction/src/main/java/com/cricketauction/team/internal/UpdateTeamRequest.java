package com.cricketauction.team.internal;

/**
 * Body of {@code PUT /api/v1/auctions/{id}/teams/{teamId}}. Fields are {@code Object} so wrong JSON types
 * are reported by {@link TeamValidator} without coercion (FEAT-003 BR-8, BR-9).
 */
record UpdateTeamRequest(Object name, Object ownerPhone, Object version) {
}
