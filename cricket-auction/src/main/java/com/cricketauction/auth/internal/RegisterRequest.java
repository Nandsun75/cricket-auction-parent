package com.cricketauction.auth.internal;

/** Body of POST /api/v1/auth/register. Validated by {@link InputValidator}, not by annotations (BR-16). */
record RegisterRequest(String firstName, String lastName, String phone) {
}
