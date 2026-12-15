package com.cricketauction.player.internal;

import com.cricketauction.common.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Player bulk upload from Excel and its job status (FEAT-005). Both endpoints are owner-only. */
@RestController
@RequestMapping("/api/v1/auctions/{id}/players/bulk")
class BulkUploadController {

    private final BulkUploadService bulkUploads;

    BulkUploadController(BulkUploadService bulkUploads) {
        this.bulkUploads = bulkUploads;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Upload players from an Excel file (owner only, DRAFT auctions)",
            description = "multipart/form-data with one part 'file': a .xlsx workbook of at most 5 MB with 1 to "
                    + "1,000 player rows. Only the first sheet is read; row 1 is the header. Columns are matched "
                    + "ignoring case, spaces, hyphens and underscores: firstName and role are required, lastName, "
                    + "phone and basePrice optional, others ignored. A name that is TRUE or FALSE, a number "
                    + "cell (dates included), an error cell or text of only digits (007, 1,000, 12.5) is a row "
                    + "error, and so is a name starting with a digit (2Pac); a digit later (Rohit2) is fine. Roles accept any spelling of Batsman, Bowler, "
                    + "All-rounder or Wicket-keeper (non-letters ignored). Returns 202 with the job and a Location "
                    + "header; the import runs in the background. Bad rows are skipped and listed in the job's "
                    + "errors as {row, field, message} (row = Excel row number). A phone already used in the "
                    + "auction or by an earlier row is a row error; rows that no longer fit under the 1,000 player "
                    + "cap when their batch runs fail with field 'player'. Imported rows with a registered Indian "
                    + "mobile number are linked to that user (FEAT-021). Refused with 409 PLAYER_LIMIT_REACHED "
                    + "when the current players plus the file's valid rows would exceed 1,000, and with 409 "
                    + "BULK_UPLOAD_IN_PROGRESS while another job of the auction runs. A request over the "
                    + "server's 10 MB upload limit gets 413 BULK_FILE_TOO_LARGE before any other check.")
    ResponseEntity<BulkJobResponse> upload(
            @PathVariable String id,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal Jwt jwt) {
        if (file == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                    .withProperty("fieldErrors", List.of(Map.of("field", "file", "message", "is required")));
        }
        BulkJobResponse job = bulkUploads.submit(id, userId(jwt), file);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/auctions/" + job.auctionId() + "/players/bulk/" + job.jobId()))
                .body(job);
    }

    @GetMapping("/{jobId}")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Get a player bulk upload job (owner only)",
            description = "status is RUNNING, COMPLETED or FAILED. While RUNNING, importedRows and failedRows "
                    + "are null and errors is empty. FAILED means the job stopped (for example the application "
                    + "restarted); rows already imported stay.")
    BulkJobResponse get(
            @PathVariable String id,
            @PathVariable String jobId,
            @AuthenticationPrincipal Jwt jwt) {
        return bulkUploads.get(id, jobId, userId(jwt));
    }

    private static long userId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
