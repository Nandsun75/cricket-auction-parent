package com.cricketauction.auth.internal;

/** Body of POST /api/v1/auth/login. {@code phone} stays {@code Object}: strict JSON types (BR-13). */
record LoginRequest(Object phone) {
}
