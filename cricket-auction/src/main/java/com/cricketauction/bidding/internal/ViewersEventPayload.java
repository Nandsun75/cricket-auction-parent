package com.cricketauction.bidding.internal;

/** Data of the SSE {@code viewers} event: open live streams for the auction on this instance (FEAT-026 BR-3). */
record ViewersEventPayload(int count) {
}
