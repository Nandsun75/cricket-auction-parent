package com.cricketauction.player.internal;

import java.util.List;

/** Paginated response for completed auction results (FEAT-015 BR-6). */
record ResultsPageResponse<T>(List<T> items, int page, int size, long totalElements) {
}
