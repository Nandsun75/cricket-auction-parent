package com.cricketauction.auth.internal.otp;

/** The provider failed or timed out (anything except a normal wrong/expired answer). */
public class OtpProviderException extends RuntimeException {

    public OtpProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}
