package com.cricketauction.player.internal;

/**
 * One failing field of one Excel row of a bulk upload (FEAT-005 BR-7). {@code row} is the Excel row number
 * (header = row 1). The message never contains the cell value.
 */
record BulkRowError(int row, String field, String message) {
}
