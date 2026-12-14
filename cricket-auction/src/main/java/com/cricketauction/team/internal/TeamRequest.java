package com.cricketauction.team.internal;

/**
 * Body of {@code POST /api/v1/auctions/{id}/teams}. Fields are {@code Object} so wrong JSON types are
 * reported by {@link TeamValidator} without coercion (FEAT-003 BR-8).
 */
record TeamRequest(Object name, Object ownerPhone) {
}
