package com.cricketauction.auth.internal;

/**
 * Body of POST /api/v1/auth/guest (FEAT-029). Fields are {@code Object} so a wrong JSON type is reported by
 * {@link InputValidator} instead of being coerced.
 */
record GuestRequest(Object firstName, Object lastName) {
}
