package com.cricketauction.auth.internal;

/** Body of POST /api/v1/auth/register/verify. Fields stay {@code Object}: strict JSON types (BR-24). */
record VerifyRequest(Object challengeId, Object code) {
}
