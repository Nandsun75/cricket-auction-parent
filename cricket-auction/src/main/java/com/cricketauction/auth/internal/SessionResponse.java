package com.cricketauction.auth.internal;

/** Answer of a successful verify (ADR-0019, E2-Q8). {@code lastName} may be null. */
record SessionResponse(String accessToken, String tokenType, long expiresIn, String refreshToken,
                       String firstName, String lastName) {
}
