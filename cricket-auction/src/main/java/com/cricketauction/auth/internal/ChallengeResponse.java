package com.cricketauction.auth.internal;

/** 202 answer of /register: seconds until the code expires and until a new one may be requested. */
record ChallengeResponse(String challengeId, long expiresIn, long resendAfter) {
}
