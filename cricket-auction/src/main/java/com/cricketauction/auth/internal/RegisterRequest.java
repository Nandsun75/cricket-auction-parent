package com.cricketauction.auth.internal;

/**
 * Body of POST /api/v1/auth/register. Fields are {@code Object} so a wrong JSON type is reported by
 * {@link InputValidator} instead of being coerced (BR-24); validated there, not by annotations (BR-16).
 */
record RegisterRequest(Object firstName, Object lastName, Object phone) {
}
