package com.cricketauction.auth.internal;

/** Answer of a successful refresh: tokens only, no names (BR-2, E2-Q8). */
record RefreshResponse(String accessToken, String tokenType, long expiresIn, String refreshToken) {
}
