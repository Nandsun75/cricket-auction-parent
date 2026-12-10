package com.cricketauction.common.web;

import org.springframework.http.HttpStatus;

/**
 * Base class for business errors. Rendered as RFC 7807 problem details by {@link GlobalExceptionHandler},
 * with the stable {@code errorCode} that API clients and tests rely on (e.g. {@code BID_ABOVE_CAP}).
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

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
}
