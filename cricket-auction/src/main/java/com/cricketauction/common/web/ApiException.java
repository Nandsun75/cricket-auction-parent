package com.cricketauction.common.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * Base class for business errors. Rendered as RFC 7807 problem details by {@link GlobalExceptionHandler},
 * with the stable {@code errorCode} that API clients and tests rely on (e.g. {@code BID_ABOVE_CAP}).
 * Optional extras: a {@code Retry-After} header and additional problem properties (e.g. {@code attemptsLeft}).
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;
    private Long retryAfterSeconds;
    private final Map<String, Object> properties = new LinkedHashMap<>();

    public ApiException(HttpStatus status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HttpStatus status() {
        return status;
    }

    public String errorCode() {
        return errorCode;
    }

    /** Adds a {@code Retry-After} header (seconds) to the response. */
    public ApiException withRetryAfter(long seconds) {
        this.retryAfterSeconds = seconds;
        return this;
    }

    /** Adds an extra property to the problem detail body. */
    public ApiException withProperty(String name, Object value) {
        this.properties.put(name, value);
        return this;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public Map<String, Object> properties() {
        return Map.copyOf(properties);
    }
}
