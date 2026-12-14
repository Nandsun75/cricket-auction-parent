package com.cricketauction.player.internal;

import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.async.ExecutorConfig;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.internal.BulkRowValidator.RowResult;
import com.cricketauction.player.internal.BulkWorkbookReader.SheetRow;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Player bulk upload from Excel (FEAT-005, LLD D-8, D-9). The file is read and every row validated at
 * submission; one transaction then locks the auction ({@code lockForAdd}), checks that no job runs and that
 * the valid rows fit under the player cap, and inserts the job. The import runs on
 * {@link ExecutorConfig#BULK_UPLOAD_EXECUTOR} in batches, each batch taking {@code lockForAdd}, recounting the
 * players and refreshing the job's heartbeat. Imported rows are linked to registered users (FEAT-021).
 */
@Service
class BulkUploadService {

    static final String DUPLICATE_PHONE_MESSAGE = "phone already used by another player in this auction";
    static final String LIMIT_FIELD = "player";
    static final String LIMIT_MESSAGE = "player limit reached";

    private static final Logger log = LoggerFactory.getLogger(BulkUploadService.class);
    private static final TypeReference<List<BulkRowError>> ERROR_LIST = new TypeReference<>() {
    };
    private static final int MAX_FILE_NAME_LENGTH = 255;

    private final BulkJobRepository jobs;
    private final PlayerRepository players;
    private final AuctionGuard auctionGuard;
    private final AuctionDirectory auctionDirectory;
    private final PlayerUserLinker userLinker;
    private final PlayerProperties playerProperties;
    private final BulkUploadProperties properties;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate transaction;
    private final TaskExecutor executor;
    private final Clock clock;

    BulkUploadService(
            BulkJobRepository jobs,
            PlayerRepository players,
            AuctionGuard auctionGuard,
            AuctionDirectory auctionDirectory,
            PlayerUserLinker userLinker,
            PlayerProperties playerProperties,
            BulkUploadProperties properties,
            JsonMapper jsonMapper,
            PlatformTransactionManager transactionManager,
            @Qualifier(ExecutorConfig.BULK_UPLOAD_EXECUTOR) TaskExecutor executor,
            Clock clock) {
        this.jobs = jobs;
        this.players = players;
        this.auctionGuard = auctionGuard;
        this.auctionDirectory = auctionDirectory;
        this.userLinker = userLinker;
        this.playerProperties = playerProperties;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.transaction = new TransactionTemplate(transactionManager);
        this.executor = executor;
        this.clock = clock;
    }

    /** Valid rows waiting for the import. */
    record PendingRow(int row, PlayerValidator.ValidPlayer player) {
    }

    /**
     * Checks in the order of BR-13 (auction, owner, DRAFT, running job, size, file, cap), creates the job and
     * starts it after commit.
     */
    BulkJobResponse submit(String auctionPublicId, long actingUserId, MultipartFile file) {
        transaction.executeWithoutResult(status -> {
            AuctionRef auction = auctionGuard.lockForChange(
                    auctionPublicId, actingUserId, ChangeScope.PLAYER_BULK_UPLOAD);
            if (jobs.hasLiveRunning(auction.id(), staleBefore())) {
                throw inProgress();
            }
        });

        if (file.getSize() > BulkWorkbookReader.MAX_FILE_BYTES) {
            throw BulkWorkbookReader.tooLarge();
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BULK_FILE_INVALID",
                    "File must be a readable .xlsx workbook.");
        }
        List<SheetRow> rows = BulkWorkbookReader.read(bytes);
        String fileName = safeFileName(file.getOriginalFilename());

        Submitted submitted = Objects.requireNonNull(transaction.execute(status ->
                createJob(auctionPublicId, actingUserId, rows, fileName)));
        FinalLog.event("async", "bulk-upload.started",
                "jobId=" + submitted.job().id() + " rows=" + rows.size());
        return BulkJobResponse.from(submitted.job(), submitted.auctionPublicId(), List.of());
    }

    private record Submitted(BulkJobRepository.JobRow job, String auctionPublicId) {
    }

    private Submitted createJob(String auctionPublicId, long actingUserId, List<SheetRow> rows, String fileName) {
        AuctionRef auction = auctionGuard.lockForAdd(auctionPublicId, actingUserId, ChangeScope.PLAYER_BULK_UPLOAD);
        Instant now = nowMicros();
        jobs.failStale(auction.id(), staleBefore(), now);
        if (jobs.hasLiveRunning(auction.id(), staleBefore())) {
            throw inProgress();
        }

        List<PendingRow> pending = new ArrayList<>();
        List<BulkRowError> errors = new ArrayList<>();
        int failedRows = 0;
        for (SheetRow row : rows) {
            RowResult result = BulkRowValidator.validate(row, auction.minBid(), auction.budgetPerTeam());
            if (result.valid()) {
                pending.add(new PendingRow(result.row(), result.player()));
            } else {
                failedRows++;
                errors.addAll(result.errors());
            }
        }

        int maxPlayers = playerProperties.maxPlayers();
        int currentPlayers = players.countByAuction(auction.id());
        if (currentPlayers + pending.size() > maxPlayers) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAYER_LIMIT_REACHED",
                    "The file's valid rows would take the auction over the maximum of " + maxPlayers
                            + " players.")
                    .withProperty("currentPlayers", currentPlayers)
                    .withProperty("maxPlayers", maxPlayers);
        }

        long jobId;
        try {
            jobId = jobs.insertRunning(auction.id(), fileName, rows.size(), failedRows, toJson(errors), now);
        } catch (DuplicateKeyException e) {
            throw inProgress();
        }
        startAfterCommit(jobId, auction, List.copyOf(pending));
        return new Submitted(jobs.findById(jobId).orElseThrow(), auction.publicId());
    }

    private void startAfterCommit(long jobId, AuctionRef auction, List<PendingRow> pending) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    executor.execute(() -> run(jobId, auction.publicId(), auction.ownerUserId(), pending));
                } catch (TaskRejectedException e) {
                    log.warn("Bulk upload job {} could not be started", jobId, e);
                    markFailed(jobId);
                }
            }
        });
    }

    /** Imports the valid rows batch by batch; ends COMPLETED, or FAILED when the job cannot go on. */
    void run(long jobId, String auctionPublicId, long ownerUserId, List<PendingRow> pending) {
        try {
            int batchSize = properties.batchSize();
            for (int from = 0; from < pending.size(); from += batchSize) {
                List<PendingRow> batch = pending.subList(from, Math.min(from + batchSize, pending.size()));
                Boolean stillRunning = transaction.execute(status -> {
                    if (importBatch(jobId, auctionPublicId, ownerUserId, batch)) {
                        return true;
                    }
                    status.setRollbackOnly();
                    return false;
                });
                if (!Boolean.TRUE.equals(stillRunning)) {
                    log.warn("Bulk upload job {} stopped: it is no longer running", jobId);
                    return;
                }
                pause();
            }
            transaction.executeWithoutResult(status -> jobs.finish(jobId, BulkJobRepository.Status.COMPLETED,
                    nowMicros()));
            BulkJobRepository.JobRow job = jobs.findById(jobId).orElseThrow();
            FinalLog.event("async", "bulk-upload.finished",
                    "jobId=" + jobId + " imported=" + job.importedRows() + " failed=" + job.failedRows());
            // ADR-0007: the request's final_log is usually written already; this line keeps its requestId
            log.info("bulk-upload.finished jobId={} imported={} failed={}", jobId, job.importedRows(),
                    job.failedRows());
        } catch (RuntimeException e) {
            log.warn("Bulk upload job {} failed", jobId, e);
            markFailed(jobId);
        }
    }

    private boolean importBatch(long jobId, String auctionPublicId, long ownerUserId, List<PendingRow> batch) {
        AuctionRef auction = auctionGuard.lockForAdd(auctionPublicId, ownerUserId, ChangeScope.PLAYER_BULK_UPLOAD);
        Instant now = nowMicros();
        int maxPlayers = playerProperties.maxPlayers();
        int current = players.countByAuction(auction.id());

        List<String> phones = batch.stream().map(r -> r.player().phone()).filter(Objects::nonNull).toList();
        Set<String> usedPhones = new HashSet<>(jobs.findUsedPhones(auction.id(), phones));

        int imported = 0;
        List<BulkRowError> errors = new ArrayList<>();
        for (PendingRow row : batch) {
            String phone = row.player().phone();
            if (phone != null && usedPhones.contains(phone)) {
                errors.add(new BulkRowError(row.row(), "phone", DUPLICATE_PHONE_MESSAGE));
            } else if (current >= maxPlayers) {
                errors.add(new BulkRowError(row.row(), LIMIT_FIELD, LIMIT_MESSAGE));
            } else {
                players.insert(auction.id(), row.player(), userLinker.userIdFor(phone), now);
                current++;
                imported++;
                if (phone != null) {
                    usedPhones.add(phone);
                }
            }
        }
        return jobs.recordBatch(jobId, imported, errors.size(), toJson(errors), now) == 1;
    }

    private void pause() {
        Duration delay = properties.batchDelayMs();
        if (delay.isZero()) {
            return;
        }
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bulk upload interrupted", e);
        }
    }

    private void markFailed(long jobId) {
        try {
            transaction.executeWithoutResult(status -> jobs.finish(jobId, BulkJobRepository.Status.FAILED,
                    nowMicros()));
        } catch (RuntimeException e) {
            log.warn("Bulk upload job {} could not be marked FAILED", jobId, e);
        }
    }

    BulkJobResponse get(String auctionPublicId, String rawJobId, long actingUserId) {
        return transaction.execute(status -> {
            AuctionRef auction = auctionDirectory.find(auctionPublicId);
            if (auction.ownerUserId() != actingUserId) {
                throw new ApiException(HttpStatus.FORBIDDEN, "NOT_AUCTION_OWNER",
                        "Only the auction owner can perform this action.");
            }
            Long jobId = PlayerValidator.parsePositiveId(rawJobId);
            BulkJobRepository.JobRow job = jobId == null ? null
                    : jobs.findById(jobId).filter(j -> j.auctionId() == auction.id()).orElse(null);
            if (job == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND", "Bulk upload job not found.");
            }
            return BulkJobResponse.from(job, auction.publicId(), fromJson(job.errorsJson()));
        });
    }

    /** True while the auction has a RUNNING job with a fresh heartbeat (BR-11). */
    boolean isRunning(long auctionId) {
        return jobs.hasLiveRunning(auctionId, staleBefore());
    }

    /** Jobs left RUNNING by a stopped copy of the app are marked FAILED at start-up (BR-9). */
    @EventListener(ApplicationReadyEvent.class)
    void failInterruptedJobs() {
        try {
            Integer failed = transaction.execute(status -> jobs.failStale(null, staleBefore(), nowMicros()));
            if (failed != null && failed > 0) {
                log.warn("Marked {} interrupted bulk upload job(s) FAILED", failed);
            }
        } catch (RuntimeException e) {
            log.warn("Could not check for interrupted bulk upload jobs", e);
        }
    }

    @EventListener
    void onAuctionDeleting(AuctionDeleting event) {
        jobs.deleteAllByAuction(event.auctionId());
    }

    static String safeFileName(String original) {
        if (original == null) {
            return null;
        }
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        StringBuilder clean = new StringBuilder();
        name.codePoints().filter(cp -> !Character.isISOControl(cp)).forEach(clean::appendCodePoint);
        String result = clean.toString().strip();
        if (result.isEmpty()) {
            return null;
        }
        if (result.codePointCount(0, result.length()) > MAX_FILE_NAME_LENGTH) {
            result = result.substring(0, result.offsetByCodePoints(0, MAX_FILE_NAME_LENGTH));
        }
        return result;
    }

    private Instant staleBefore() {
        return clock.instant().minus(properties.staleAfter());
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private String toJson(List<BulkRowError> errors) {
        return jsonMapper.writeValueAsString(errors);
    }

    private List<BulkRowError> fromJson(String json) {
        return json == null ? List.of() : jsonMapper.readValue(json, ERROR_LIST);
    }

    private static ApiException inProgress() {
        return new ApiException(HttpStatus.CONFLICT, "BULK_UPLOAD_IN_PROGRESS",
                "A player bulk upload is already running for this auction.");
    }
}
