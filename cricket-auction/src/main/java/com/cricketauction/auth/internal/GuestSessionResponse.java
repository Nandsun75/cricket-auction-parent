package com.cricketauction.auth.internal;

/**
 * Answer of POST /api/v1/auth/guest (FEAT-029, ADR-0026): the same body as a verify, plus {@code guest = true}.
 * {@code lastName} may be null.
 */
record GuestSessionResponse(String accessToken, String tokenType, long expiresIn, String refreshToken,
                            String firstName, String lastName, boolean guest) {
}
