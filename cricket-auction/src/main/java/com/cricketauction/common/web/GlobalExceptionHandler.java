package com.cricketauction.common.web;

import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.logging.RequestLogContext;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every error into an RFC 7807 problem detail with {@code errorCode} and {@code requestId}
 * properties, and records it in the request's final_log.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApi(ApiException e) {
        ProblemDetail body = problem(e, e.status(), e.errorCode(), e.getMessage());
        e.properties().forEach(body::setProperty);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(e.status())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (e.retryAfterSeconds() != null) {
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds()));
        }
        return response.body(body);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleConcurrentUpdate(OptimisticLockingFailureException e) {
        ProblemDetail body = problem(e, HttpStatus.CONFLICT, "CONCURRENT_UPDATE",
                "The resource was changed by another request. Reload and try again.");
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException e) {
        ProblemDetail body = problem(e, HttpStatus.FORBIDDEN, "FORBIDDEN", "You are not allowed to do this.");
        return ResponseEntity.status(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception e) {
        log.error("Unhandled error", e);
        ProblemDetail body = problem(e, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected error.");
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail body = problem(e, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.");
        List<Map<String, String>> fieldErrors = e.getBindingResult().getFieldErrors().stream()
                .map(f -> Map.of("field", f.getField(), "message", String.valueOf(f.getDefaultMessage())))
                .toList();
        body.setProperty("fieldErrors", fieldErrors);
        return ResponseEntity.badRequest().body(body);
    }

    /**
     * An unreadable or non-object JSON body on any {@code /api/v1/} endpoint is a validation failure without
     * field errors (EPIC-001 D-1, FEAT-001 BR-20, FEAT-002 BR-12).
     */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException e,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (request instanceof ServletWebRequest web && web.getRequest().getRequestURI().startsWith("/api/v1/")) {
            return ResponseEntity.badRequest()
                    .body(problem(e, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed."));
        }
        return super.handleHttpMessageNotReadable(e, headers, status, request);
    }

    /**
     * Payloads exceeding Spring's multipart limit render with FEAT-004's {@code PHOTO_TOO_LARGE}, FEAT-014's
     * {@code LOGO_TOO_LARGE}, or FEAT-005's {@code BULK_FILE_TOO_LARGE}.
     */
    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException e,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String uri = request instanceof ServletWebRequest web ? web.getRequest().getRequestURI() : null;
        if (isBulkUpload(uri)) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                    .body(problem(e, HttpStatus.CONTENT_TOO_LARGE, "BULK_FILE_TOO_LARGE",
                            "File must be at most 5 MB."));
        }
        if (isTeamLogo(uri)) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                    .body(problem(e, HttpStatus.CONTENT_TOO_LARGE, "LOGO_TOO_LARGE",
                            "Logo must be at most 5 MB."));
        }
        if (isAuctionImage(uri)) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                    .body(problem(e, HttpStatus.CONTENT_TOO_LARGE, "IMAGE_TOO_LARGE",
                            "The image must be at most 5 MB."));
        }
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(problem(e, HttpStatus.CONTENT_TOO_LARGE, "PHOTO_TOO_LARGE",
                        "Photo must be at most 5 MB."));
    }

    private static boolean isBulkUpload(String uri) {
        return uri != null && uri.matches("^/api/v1/auctions/[^/]+/players/bulk/?$");
    }

    private static boolean isAuctionImage(String uri) {
        return uri != null && uri.matches("^/api/v1/auctions/[^/]+/image/?$");
    }

    private static boolean isTeamLogo(String uri) {
        return uri != null && uri.matches("^/api/v1/auctions/[^/]+/teams/[^/]+/logo/?$");
    }

    /** Framework errors (bad JSON, 404, 405, ...) keep Spring's status; we add our properties. */
    @Override
    protected ResponseEntity<Object> createResponseEntity(Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail detail && detail.getProperties() == null) {
            String code = HttpStatus.resolve(statusCode.value()) != null
                    ? HttpStatus.valueOf(statusCode.value()).name() : "HTTP_" + statusCode.value();
            detail.setProperty("errorCode", code);
            addRequestId(detail);
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    private ProblemDetail problem(Exception e, HttpStatus status, String errorCode, String detail) {
        FinalLog.error(e, errorCode);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("https://cricketauction.dev/problems/" + errorCode.toLowerCase().replace('_', '-')));
        problem.setProperty("errorCode", errorCode);
        addRequestId(problem);
        return problem;
    }

    private static void addRequestId(ProblemDetail problem) {
        RequestLogContext context = FinalLog.current();
        if (context != null) {
            problem.setProperty("requestId", context.requestId());
        }
    }
}
