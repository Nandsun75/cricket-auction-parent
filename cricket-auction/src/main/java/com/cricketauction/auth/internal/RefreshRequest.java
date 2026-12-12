package com.cricketauction.auth.internal;

/**
 * Body of POST /api/v1/auth/refresh and /api/v1/auth/logout. The field is {@code Object} so a wrong JSON
 * type is reported by {@link InputValidator} instead of being coerced (FEAT-001 BR-24).
 */
record RefreshRequest(Object refreshToken) {
}
