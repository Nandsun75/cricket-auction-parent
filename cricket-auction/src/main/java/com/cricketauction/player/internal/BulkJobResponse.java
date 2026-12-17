package com.cricketauction.player.internal;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * A bulk upload job (FEAT-005 API contract). While {@code RUNNING}, {@code importedRows} and {@code failedRows}
 * are {@code null}, {@code errors} is empty and {@code finishedAt} is {@code null}.
 */
record BulkJobResponse(
        long jobId,
        String auctionId,
        String status,
        String fileName,
        Integer totalRows,
        Integer importedRows,
        Integer failedRows,
        List<BulkRowError> errors,
        Instant createdAt,
        Instant finishedAt) {

    static BulkJobResponse from(BulkJobRepository.JobRow job, String auctionPublicId, List<BulkRowError> errors) {
        boolean running = job.status() == BulkJobRepository.Status.RUNNING;
        List<BulkRowError> sorted = running ? List.of()
                : errors.stream().sorted(Comparator.comparingInt(BulkRowError::row)).toList();
        return new BulkJobResponse(
                job.id(),
                auctionPublicId,
                job.status().name(),
                job.fileName(),
                job.totalRows(),
                running ? null : job.importedRows(),
                running ? null : job.failedRows(),
                sorted,
                job.createdAt(),
                job.finishedAt());
    }
}
