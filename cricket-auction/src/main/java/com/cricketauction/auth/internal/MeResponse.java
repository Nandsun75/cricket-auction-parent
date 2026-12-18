package com.cricketauction.auth.internal;

/**
 * Answer of GET /api/v1/me: the caller's own account (FEAT-029 BR-5). {@code phone} is the caller's own E.164
 * number, and {@code null} for a guest; {@code lastName} may be null.
 */
record MeResponse(long id, String firstName, String lastName, String phone, boolean guest) {
}
