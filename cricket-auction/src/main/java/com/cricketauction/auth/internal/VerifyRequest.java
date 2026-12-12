package com.cricketauction.auth.internal;

/** Body of POST /api/v1/auth/register/verify. Validated by {@link InputValidator}. */
record VerifyRequest(String challengeId, String code) {
}
