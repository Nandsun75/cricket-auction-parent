package com.cricketauction.auth;

/**
 * Read-only projection of a registered user exposed to other modules (ADR-0023, FEAT-022).
 * Raw E.164 phone numbers stay encapsulated inside the {@code auth} module; callers receive only
 * {@code phoneMasked} (e.g. {@code 98******10}). {@code lastName} may be {@code null}.
 */
public record UserSummary(long id, String firstName, String lastName, String phoneMasked) {
}
