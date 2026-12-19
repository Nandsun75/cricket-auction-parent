package com.cricketauction.auth.internal;

import com.cricketauction.auth.UserRegistered;
import com.cricketauction.auth.internal.InputValidator.ValidLogin;
import com.cricketauction.auth.internal.InputValidator.ValidRegistration;
import com.cricketauction.auth.internal.InputValidator.ValidVerification;
import com.cricketauction.auth.internal.OtpRequestRepository.CountedTry;
import com.cricketauction.auth.internal.OtpRequestRepository.PhoneRow;
import com.cricketauction.auth.internal.UserRepository.UserRow;
import com.cricketauction.auth.internal.otp.OtpProvider;
import com.cricketauction.auth.internal.otp.OtpProvider.CheckResult;
import com.cricketauction.auth.internal.otp.OtpProvider.StartResult;
import com.cricketauction.auth.internal.otp.OtpProviderException;
import com.cricketauction.auth.internal.otp.TwilioCircuitBreaker;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.metrics.BusinessMetrics;
import com.cricketauction.common.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Request and verify an OTP (ADR-0019, ADR-0020, FEAT-001 register, FEAT-011 login, FEAT-013 Twilio Verify and
 * dev test numbers). Phone numbers and codes never reach a log line or a FinalLog event.
 */
@Service
class OtpService {

    static final String REGISTER = "REGISTER";
    static final String LOGIN = "LOGIN";
    private static final String TEST_CODE = "TEST_CODE";
    private static final String PENDING = "PENDING";
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration DAY = Duration.ofDays(1);
    private static final long PROVIDER_RETRY_AFTER_SECONDS = 120;
    private static final long LOCK_RETRY_AFTER_SECONDS = 600;
    private static final String BUSY = "Our servers are busy right now. Please try again in 2 minutes.";

    /** Result of a successful verify: {@code created} is true for a new account (201), false for a login (200). */
    record Verified(boolean created, SessionResponse session) {
    }

    private final OtpRequestRepository requests;
    private final UserRepository users;
    private final TokenService tokens;
    private final OtpProvider provider;
    private final TwilioCircuitBreaker breaker;
    private final OtpProperties props;
    private final SmsProperties sms;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final AuthMetrics metrics;
    private final GuestAccounts guests;

    OtpService(OtpRequestRepository requests, UserRepository users, TokenService tokens, OtpProvider provider,
               TwilioCircuitBreaker breaker, OtpProperties props, SmsProperties sms, TransactionTemplate tx,
               ApplicationEventPublisher events, Clock clock, AuthMetrics metrics, GuestAccounts guests) {
        this.requests = requests;
        this.users = users;
        this.tokens = tokens;
        this.provider = provider;
        this.breaker = breaker;
        this.props = props;
        this.sms = sms;
        this.tx = tx;
        this.events = events;
        this.clock = clock;
        this.metrics = metrics;
        this.guests = guests;
    }

    ChallengeResponse requestRegistration(ValidRegistration reg, String clientIp) {
        return requestRegistration(reg, clientIp, null);
    }

    /** {@code guestUserId}: the guest whose valid token came with the request (FEAT-030), or {@code null}. */
    ChallengeResponse requestRegistration(ValidRegistration reg, String clientIp, Long guestUserId) {
        return countRequest(REGISTER, () -> startRegistration(reg, clientIp, guestUserId));
    }

    private ChallengeResponse startRegistration(ValidRegistration reg, String clientIp, Long guestUserId) {
        boolean testNumber = checkRequestPreconditions(reg.phone());
        Instant now = clock.instant();
        UUID challengeId = UUID.randomUUID();
        String phone = reg.phoneE164();

        tx.executeWithoutResult(status -> {
            requests.lockNumber(phone);
            requests.deleteOlderThan(now.minus(DAY), 100);
            checkIpLimit(clientIp, now);
            List<PhoneRow> rows = requests.findPhoneRows(phone, now.minus(DAY));
            int maxAttempts = checkNumberLimits(rows, now);
            if (!testNumber) {
                checkDailyCap(now);
            }
            requests.supersedeLiveChallenges(phone, now);
            requests.insert(challengeId, REGISTER, phone, reg.firstName(), reg.lastName(), clientIp,
                    testNumber ? TEST_CODE : PENDING, now, now.plus(props.validity()), maxAttempts, guestUserId);
        });

        return finishRequest(REGISTER, challengeId, phone, testNumber);
    }

    /** Login (FEAT-011): an unknown number is refused with a committed NOT_REGISTERED row and nothing is sent. */
    ChallengeResponse requestLogin(ValidLogin login, String clientIp) {
        return requestLogin(login, clientIp, null);
    }

    /** {@code guestUserId}: the guest whose valid token came with the request (FEAT-030), or {@code null}. */
    ChallengeResponse requestLogin(ValidLogin login, String clientIp, Long guestUserId) {
        return countRequest(LOGIN, () -> startLogin(login, clientIp, guestUserId));
    }

    private ChallengeResponse startLogin(ValidLogin login, String clientIp, Long guestUserId) {
        boolean testNumber = checkRequestPreconditions(login.phone());
        Instant now = clock.instant();
        UUID challengeId = UUID.randomUUID();
        String phone = login.phoneE164();

        Boolean registered = tx.execute(status -> {
            requests.lockNumber(phone);
            requests.deleteOlderThan(now.minus(DAY), 100);
            checkIpLimit(clientIp, now);
            if (!users.existsByPhone(phone)) {
                requests.insert(challengeId, LOGIN, phone, null, null, clientIp, "NOT_REGISTERED", now, null, 0);
                return false;
            }
            List<PhoneRow> rows = requests.findPhoneRows(phone, now.minus(DAY));
            int maxAttempts = checkNumberLimits(rows, now);
            if (!testNumber) {
                checkDailyCap(now);
            }
            requests.supersedeLiveChallenges(phone, now);
            requests.insert(challengeId, LOGIN, phone, null, null, clientIp,
                    testNumber ? TEST_CODE : PENDING, now, now.plus(props.validity()), maxAttempts, guestUserId);
            return true;
        });
        if (!Boolean.TRUE.equals(registered)) {
            FinalLog.event("auth", "login.not-registered");
            throw new ApiException(HttpStatus.NOT_FOUND, "PHONE_NOT_REGISTERED",
                    "This mobile number is not registered. Please register first.");
        }
        return finishRequest(LOGIN, challengeId, phone, testNumber);
    }

    /** Counts every refused request by its error code; {@link #finishRequest} counts the successful ones. */
    private ChallengeResponse countRequest(String purpose, Supplier<ChallengeResponse> request) {
        try {
            return request.get();
        } catch (ApiException e) {
            metrics.otpRequested(purpose, BusinessMetrics.outcome(e.errorCode()));
            throw e;
        }
    }

    private boolean checkRequestPreconditions(String rawPhone) {
        boolean testNumber = props.testNumbers().contains(rawPhone);
        if (testNumber) {
            return true;
        }
        if (!sms.realSmsEnabled()) {
            FinalLog.event("auth", "otp.refused", "not-a-test-number");
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOT_A_TEST_NUMBER",
                    "This mobile number is not allowed while real SMS is disabled in dev.");
        }
        ensureTwilioAvailable();
        return false;
    }

    private ChallengeResponse finishRequest(String purpose, UUID challengeId, String phone, boolean testNumber) {
        if (testNumber) {
            FinalLog.event("auth", "otp.test-code");
            metrics.otpRequested(purpose, "test_code");
            return new ChallengeResponse(challengeId.toString(), props.validity().toSeconds(),
                    props.resendWait().toSeconds());
        }
        ChallengeResponse response = sendCode(challengeId, phone);
        metrics.otpRequested(purpose, "sent");
        return response;
    }

    private ChallengeResponse sendCode(UUID challengeId, String phone) {
        StartResult started;
        try {
            started = FinalLog.timed("sms", "otp.start", () -> provider.start(phone));
        } catch (OtpProviderException e) {
            requests.markSendFailed(challengeId);
            FinalLog.event("auth", "otp.send-failed");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_SEND_FAILED", BUSY)
                    .withRetryAfter(PROVIDER_RETRY_AFTER_SECONDS);
        }
        switch (started) {
            case StartResult.Sent sent -> requests.markSent(challengeId, sent.sid());
            case StartResult.Locked() -> {
                requests.markSendFailed(challengeId);
                FinalLog.event("auth", "otp.rate-limited");
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "OTP_RATE_LIMITED",
                        "Too many requests. Please try again later.").withRetryAfter(LOCK_RETRY_AFTER_SECONDS);
            }
        }
        FinalLog.event("auth", "otp.requested");
        return new ChallengeResponse(challengeId.toString(), props.validity().toSeconds(),
                props.resendWait().toSeconds());
    }

    Verified verifyRegistration(ValidVerification verification) {
        return verifyRegistration(verification, null);
    }

    /**
     * {@code guestUserId}: the guest whose valid token came with the verify, or {@code null}; then the guest
     * remembered from the request applies, if any (FEAT-030).
     */
    Verified verifyRegistration(ValidVerification verification, Long guestUserId) {
        return verify(verification, REGISTER, guestUserId);
    }

    Verified verifyLogin(ValidVerification verification) {
        return verifyLogin(verification, null);
    }

    /** See {@link #verifyRegistration(ValidVerification, Long)}. */
    Verified verifyLogin(ValidVerification verification, Long guestUserId) {
        return verify(verification, LOGIN, guestUserId);
    }

    /** Counts every check by outcome and, once the session is committed, the new account or the login. */
    private Verified verify(ValidVerification verification, String purpose, Long guestUserId) {
        Verified verified;
        try {
            verified = check(verification, purpose, guestUserId);
        } catch (ApiException e) {
            metrics.otpVerified(purpose, BusinessMetrics.outcome(e.errorCode()));
            throw e;
        }
        metrics.otpVerified(purpose, "approved");
        if (verified.created()) {
            metrics.registered();
        } else {
            metrics.loggedIn();
        }
        return verified;
    }

    private Verified check(ValidVerification verification, String purpose, Long guestUserId) {
        Instant now = clock.instant();
        String existingOutcome = requests.findOutcome(verification.challengeId()).orElse(null);
        if (!TEST_CODE.equals(existingOutcome)) {
            ensureTwilioAvailable();
        }
        CountedTry counted = requests.countTry(verification.challengeId(), purpose, now)
                .orElseThrow(OtpService::expired);

        CheckResult result = TEST_CODE.equals(counted.outcome())
                ? checkTestCode(verification.code())
                : checkWithProvider(counted.phoneE164(), verification.code());

        return switch (result) {
            case WRONG -> {
                FinalLog.event("auth", "otp.invalid");
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_OTP", "The code is not correct.")
                        .withProperty("attemptsLeft", counted.maxAttempts() - counted.attempts());
            }
            case EXPIRED -> throw expired();
            case LOCKED -> throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "OTP_RATE_LIMITED",
                    "Too many wrong codes. Please try again later.").withRetryAfter(LOCK_RETRY_AFTER_SECONDS);
            case APPROVED -> complete(verification.challengeId(), counted, now, purpose,
                    guestUserId != null ? guestUserId : counted.guestUserId());
        };
    }

    private CheckResult checkTestCode(String code) {
        if (props.testCode().isBlank()) {
            return CheckResult.WRONG;
        }
        boolean matched = MessageDigest.isEqual(
                props.testCode().getBytes(StandardCharsets.UTF_8),
                code.getBytes(StandardCharsets.UTF_8));
        return matched ? CheckResult.APPROVED : CheckResult.WRONG;
    }

    private CheckResult checkWithProvider(String phoneE164, String code) {
        try {
            return FinalLog.timed("sms", "otp.check", () -> provider.check(phoneE164, code));
        } catch (OtpProviderException e) {
            FinalLog.event("auth", "otp.check-failed");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_CHECK_FAILED", BUSY)
                    .withRetryAfter(PROVIDER_RETRY_AFTER_SECONDS);
        }
    }

    private void ensureTwilioAvailable() {
        if (SmsProperties.TWILIO_VERIFY.equals(sms.provider()) && !breaker.isCallPermitted()) {
            FinalLog.event("auth", "otp.circuit-open");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_UNAVAILABLE", BUSY)
                    .withRetryAfter(PROVIDER_RETRY_AFTER_SECONDS);
        }
    }

    /** {@code guestUserId} is the guest to keep (FEAT-030), or {@code null} for a plain register or login. */
    private Verified complete(UUID challengeId, CountedTry counted, Instant now, String purpose, Long guestUserId) {
        return tx.execute(status -> {
            if (!requests.consume(challengeId, now)) {
                throw expired();
            }
            Optional<GuestAccounts.Result> viaGuest = guestUserId == null ? Optional.empty()
                    : guests.apply(guestUserId, purpose, counted, now);
            boolean created;
            UserRow user;
            if (viaGuest.isPresent()) {
                created = viaGuest.get().created();
                user = viaGuest.get().user();
            } else {
                var inserted = LOGIN.equals(purpose) ? Optional.<UserRow>empty()
                        : users.insertIfAbsent(counted.phoneE164(), counted.firstName(), counted.lastName(), now);
                created = inserted.isPresent();
                user = inserted.orElseGet(() -> users.touchLogin(counted.phoneE164(), now)
                        .orElseThrow(OtpService::expired));
            }
            TokenService.Tokens issued = tokens.openSession(user.id(), now);
            if (created) {
                events.publishEvent(new UserRegistered(user.id(), counted.phoneE164()));
            }
            FinalLog.event("auth", "otp.verified");
            FinalLog.event("auth", created ? "user.registered" : "user.logged-in");
            return new Verified(created, new SessionResponse(issued.accessToken(), "Bearer", issued.expiresIn(),
                    issued.refreshToken(), user.firstName(), user.lastName()));
        });
    }

    private void checkIpLimit(String clientIp, Instant now) {
        List<Instant> times = requests.findIpRequestTimes(clientIp, now.minus(HOUR));
        int limit = props.perIp().hourly();
        if (times.size() >= limit) {
            throw rateLimited(times.get(times.size() - limit).plus(HOUR), now);
        }
    }

    /** Resend wait, hourly and daily limits and the wrong-try budget. Returns the tries the new code gets. */
    private int checkNumberLimits(List<PhoneRow> allRows, Instant now) {
        List<PhoneRow> rows = allRows.stream().filter(PhoneRow::startedCode).toList();
        List<Instant> allowedAt = new ArrayList<>();

        if (!rows.isEmpty()) {
            Instant resendAt = rows.getLast().createdAt().plus(props.resendWait());
            if (resendAt.isAfter(now)) {
                allowedAt.add(resendAt);
            }
        }
        addWindowLimit(allowedAt, rows, now, HOUR, props.perNumber().hourly());
        addWindowLimit(allowedAt, rows, now, DAY, props.perNumber().daily());

        int budget = props.perNumber().dailyWrongTries();
        int wrongToday = rows.stream().mapToInt(PhoneRow::wrongTries).sum();
        if (wrongToday >= budget) {
            int remaining = wrongToday;
            for (PhoneRow row : rows) {
                remaining -= row.wrongTries();
                if (remaining < budget) {
                    allowedAt.add(row.createdAt().plus(DAY));
                    break;
                }
            }
        }
        if (!allowedAt.isEmpty()) {
            throw rateLimited(allowedAt.stream().max(Instant::compareTo).orElseThrow(), now);
        }
        return Math.min(props.maxAttempts(), budget - wrongToday);
    }

    private static void addWindowLimit(List<Instant> allowedAt, List<PhoneRow> rows, Instant now, Duration window,
                                       int limit) {
        List<PhoneRow> inWindow = rows.stream().filter(r -> r.createdAt().isAfter(now.minus(window))).toList();
        if (inWindow.size() >= limit) {
            allowedAt.add(inWindow.get(inWindow.size() - limit).createdAt().plus(window));
        }
    }

    private void checkDailyCap(Instant now) {
        if (requests.countSmsSince(now.minus(DAY)) >= props.dailySmsCap()) {
            FinalLog.event("auth", "otp.daily-cap-reached");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_UNAVAILABLE",
                    "We cannot send codes right now. Please try again later.");
        }
    }

    private static ApiException rateLimited(Instant allowedAt, Instant now) {
        long seconds = Math.max(1, (Duration.between(now, allowedAt).toMillis() + 999) / 1000);
        FinalLog.event("auth", "otp.rate-limited");
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "OTP_RATE_LIMITED",
                "Too many requests. Please try again later.").withRetryAfter(seconds);
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "OTP_EXPIRED",
                "The code has expired. Please request a new one.");
    }
}
