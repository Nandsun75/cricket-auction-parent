package com.cricketauction.auth.internal;

/**
 * Response body of {@code GET /api/v1/users/lookup} (FEAT-022 BR-3, AC-1, AC-2, AC-7).
 * Contains only the user's names; {@code lastName} is {@code null} when the account has none.
 */
record UserLookupResponse(String firstName, String lastName) {
}
