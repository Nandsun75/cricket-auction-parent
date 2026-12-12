package com.cricketauction.auth.internal.otp;

/** A per-number parameter error (HTTP 400) that must not trip the circuit breaker (ADR-0020). */
class NonOutageOtpProviderException extends OtpProviderException {

    NonOutageOtpProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}
