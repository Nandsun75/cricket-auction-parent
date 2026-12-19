package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.cricketauction.common.web.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OtpServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final String PHONE = "+919876543210";
    private static final String IP = "203.0.113.7";
    private static final ValidRegistration REG = new ValidRegistration("Ravi", "Kumar", "9876543210");
    private static final ValidLogin LOGIN = new ValidLogin("9876543210");
    private static final UUID CHALLENGE = UUID.randomUUID();
    private static final ValidVerification VERIFICATION = new ValidVerification(CHALLENGE, "123456");

    @Mock OtpRequestRepository requests;
    @Mock UserRepository users;
    @Mock OtpProvider provider;
    @Mock TokenService tokens;
    @Mock TwilioCircuitBreaker breaker;
    @Mock ApplicationEventPublisher events;
    @Mock GuestAccounts guests;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private TransactionTemplate tx;
    private OtpService service;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        });
        service = newService(List.of(), "", true, "fake");
        when(requests.findIpRequestTimes(anyString(), any())).thenReturn(List.of());
        when(requests.findPhoneRows(anyString(), any())).thenReturn(List.of());
        when(requests.countSmsSince(any())).thenReturn(0L);
        when(requests.findOutcome(any())).thenReturn(Optional.of("SENT"));
        when(provider.start(PHONE)).thenReturn(new StartResult.Sent("sid-1"));
        when(breaker.isCallPermitted()).thenReturn(true);
    }

    private OtpService newService(List<String> testNumbers, String testCode, boolean realSmsEnabled,
                                  String providerName) {
        OtpProperties props = new OtpProperties(Duration.ofSeconds(30), Duration.ofMinutes(5), 3,
                new OtpProperties.PerIp(20), new OtpProperties.PerNumber(5, 10, 10), 1000, testNumbers, testCode);
        SmsProperties sms = new SmsProperties(providerName, realSmsEnabled, new SmsProperties.Fake(""),
                SmsProperties.Twilio.defaults());
        return new OtpService(requests, users, tokens, provider, breaker, props, sms, tx, events,
                Clock.fixed(NOW, ZoneOffset.UTC), new AuthMetrics(meters), guests);
    }

    private static PhoneRow row(long secondsAgo, int attempts, boolean consumed) {
        return new PhoneRow(NOW.minusSeconds(secondsAgo), "SENT", attempts, consumed);
    }

    private ApiException refusal() {
        Throwable thrown = catchThrowable(() -> service.requestRegistration(REG, IP));
        assertThat(thrown).isInstanceOf(ApiException.class);
        return (ApiException) thrown;
    }

    private void verifyNothingStoredOrSent() {
        verify(provider, never()).start(anyString());
        verify(requests, never()).insert(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), any());
    }

    // ------------------------------------------------------------ request a code

    @Test
    void issuesACodeAndStoresTheChallengeWithoutAnyCode() {
        ChallengeResponse response = service.requestRegistration(REG, IP);

        assertThat(UUID.fromString(response.challengeId())).isNotNull();
        assertThat(response.expiresIn()).isEqualTo(300);
        assertThat(response.resendAfter()).isEqualTo(30);
        verify(requests).supersedeLiveChallenges(PHONE, NOW);
        verify(requests).insert(any(), eq("REGISTER"), eq(PHONE), eq("Ravi"), eq("Kumar"), eq(IP), eq("PENDING"),
                eq(NOW), eq(NOW.plusSeconds(300)), eq(3), isNull());
        verify(requests).markSent(any(), eq("sid-1"));
    }

    @Test
    void resendWaitGives429WithTheRemainingSeconds() {
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(List.of(row(10, 0, false)));

        ApiException e = refusal();

        assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(20);
        verifyNothingStoredOrSent();
    }

    @Test
    void sixthCodeWithinTheHourIsRefusedUntilTheOldestLeavesTheWindow() {
        List<PhoneRow> rows = new ArrayList<>();
        for (int minutesAgo : List.of(50, 40, 30, 20, 10)) {
            rows.add(row(minutesAgo * 60L, 0, false));
        }
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(rows);

        ApiException e = refusal();

        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(600);
        verifyNothingStoredOrSent();
    }

    @Test
    void eleventhCodeWithinTheDayIsRefused() {
        List<PhoneRow> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add(row(2 * 3600L + (10 - i) * 3600L, 0, false));
        }
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(rows);

        ApiException e = refusal();

        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isBetween(1L, 86_400L);
    }

    @Test
    void loginRefusalRowsDoNotCountAsCodes() {
        PhoneRow refusal = new PhoneRow(NOW.minusSeconds(5), "NOT_REGISTERED", 0, false);
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(List.of(refusal));

        assertThat(service.requestRegistration(REG, IP).challengeId()).isNotBlank();
    }

    @Test
    void newCodeGetsOnlyTheTriesLeftInTheWrongTryBudget() {
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(
                List.of(row(7200, 3, false), row(5400, 3, false), row(3600, 3, false)));

        service.requestRegistration(REG, IP);

        verify(requests).insert(any(), any(), any(), any(), any(), any(), any(), any(), any(), eq(1), isNull());
    }

    @Test
    void successfulTriesDoNotUseTheWrongTryBudget() {
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(List.of(row(7200, 1, true)));

        service.requestRegistration(REG, IP);

        verify(requests).insert(any(), any(), any(), any(), any(), any(), any(), any(), any(), eq(3), isNull());
    }

    @Test
    void tenWrongTriesRefuseNewCodesUntilTheWindowPasses() {
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(
                List.of(row(80_000, 3, false), row(5400, 3, false), row(3600, 3, false), row(3000, 1, false)));

        ApiException e = refusal();

        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(86_400 - 80_000);
        verifyNothingStoredOrSent();
    }

    @Test
    void perIpLimitCountsEveryStoredRequestInTheLastHour() {
        List<Instant> times = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            times.add(NOW.minusSeconds(3000 - i));
        }
        when(requests.findIpRequestTimes(eq(IP), any())).thenReturn(times);

        ApiException e = refusal();

        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(600);
        verifyNothingStoredOrSent();
    }

    @Test
    void dailySmsCapGives503WithoutRetryAfter() {
        when(requests.countSmsSince(any())).thenReturn(1000L);

        ApiException e = refusal();

        assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(e.errorCode()).isEqualTo("OTP_UNAVAILABLE");
        assertThat(e.getMessage()).endsWith("Please try again later.");
        assertThat(e.retryAfterSeconds()).isNull();
        verifyNothingStoredOrSent();
    }

    @Test
    void providerFailureMarksTheRequestFailedAnd503WithRetryAfter() {
        when(provider.start(PHONE)).thenThrow(new OtpProviderException("down", null));

        ApiException e = refusal();

        assertThat(e.errorCode()).isEqualTo("OTP_SEND_FAILED");
        assertThat(e.retryAfterSeconds()).isEqualTo(120);
        verify(requests).markSendFailed(any());
    }

    @Test
    void providerLockOnStartMarksFailedAndReturns429WithRetryAfter600() {
        when(provider.start(PHONE)).thenReturn(new StartResult.Locked());

        ApiException e = refusal();

        assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(600);
        verify(requests).markSendFailed(any());
    }

    // ------------------------------------------------------------ verify

    private void challengeLive(int attempts) {
        when(requests.countTry(eq(CHALLENGE), eq("REGISTER"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, "Ravi", "Kumar", "SENT", attempts, 3)));
    }

    private ApiException verifyFailure() {
        Throwable thrown = catchThrowable(() -> service.verifyRegistration(VERIFICATION));
        assertThat(thrown).isInstanceOf(ApiException.class);
        return (ApiException) thrown;
    }

    @Test
    void unusableChallengeIsOtpExpired() {
        when(requests.countTry(any(), any(), any())).thenReturn(Optional.empty());

        ApiException e = verifyFailure();

        assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(e.errorCode()).isEqualTo("OTP_EXPIRED");
        verify(provider, never()).check(anyString(), anyString());
    }

    @Test
    void wrongCodeReportsTheTriesLeft() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.WRONG);

        ApiException e = verifyFailure();

        assertThat(e.errorCode()).isEqualTo("INVALID_OTP");
        assertThat(e.properties()).containsEntry("attemptsLeft", 2);
    }

    @Test
    void lastWrongTryLeavesZeroTriesLeft() {
        challengeLive(3);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.WRONG);

        assertThat(verifyFailure().properties()).containsEntry("attemptsLeft", 0);
    }

    @Test
    void providerSayingExpiredIsOtpExpired() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.EXPIRED);

        assertThat(verifyFailure().errorCode()).isEqualTo("OTP_EXPIRED");
    }

    @Test
    void providerLockGives429WithRetryAfter600() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.LOCKED);

        ApiException e = verifyFailure();

        assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(600);
    }

    @Test
    void providerFailureOnCheckIs503OtpCheckFailed() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenThrow(new OtpProviderException("down", null));

        ApiException e = verifyFailure();

        assertThat(e.errorCode()).isEqualTo("OTP_CHECK_FAILED");
        assertThat(e.retryAfterSeconds()).isEqualTo(120);
    }

    @Test
    void rightCodeForANewNumberCreatesTheAccountWithTheTypedNames() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.insertIfAbsent(PHONE, "Ravi", "Kumar", NOW)).thenReturn(Optional.of(new UserRow(7, "Ravi", "Kumar")));
        when(tokens.openSession(7, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        OtpService.Verified verified = service.verifyRegistration(VERIFICATION);

        assertThat(verified.created()).isTrue();
        assertThat(verified.session()).isEqualTo(new SessionResponse("jwt", "Bearer", 900, "refresh", "Ravi", "Kumar"));
        verify(users, never()).touchLogin(anyString(), any());
        verify(events).publishEvent(new UserRegistered(7L, PHONE));
    }

    @Test
    void rightCodeForAKnownNumberIsALoginWithTheStoredNames() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.insertIfAbsent(anyString(), anyString(), any(), any())).thenReturn(Optional.empty());
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(3, "Asha", null)));
        when(tokens.openSession(3, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        OtpService.Verified verified = service.verifyRegistration(VERIFICATION);

        assertThat(verified.created()).isFalse();
        assertThat(verified.session().firstName()).isEqualTo("Asha");
        assertThat(verified.session().lastName()).isNull();
        verify(events, never()).publishEvent(any());
    }

    @Test
    void aParallelVerifyThatAlreadyConsumedTheChallengeIsOtpExpired() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(false);

        assertThatThrownBy(() -> service.verifyRegistration(VERIFICATION))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.errorCode()).isEqualTo("OTP_EXPIRED"));
        verify(users, never()).insertIfAbsent(anyString(), anyString(), any(), any());
    }

    // ------------------------------------------------------------ login (FEAT-011)

    @Test
    void unknownNumberGetsARefusalRowAndNothingIsSent() {
        when(users.existsByPhone(PHONE)).thenReturn(false);

        assertThatThrownBy(() -> service.requestLogin(LOGIN, IP)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e.errorCode()).isEqualTo("PHONE_NOT_REGISTERED");
        });
        verify(requests).insert(any(), eq("LOGIN"), eq(PHONE), eq(null), eq(null), eq(IP), eq("NOT_REGISTERED"),
                eq(NOW), eq(null), eq(0));
        verify(provider, never()).start(anyString());
        verify(requests, never()).findPhoneRows(anyString(), any());
    }

    @Test
    void perIpLimitIsCheckedBeforeTheRegistrationCheck() {
        when(requests.findIpRequestTimes(anyString(), any())).thenReturn(
                java.util.stream.IntStream.range(0, 20).mapToObj(i -> NOW.minusSeconds(100 - i)).toList());

        assertThatThrownBy(() -> service.requestLogin(LOGIN, IP)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED"));
        verify(users, never()).existsByPhone(anyString());
    }

    @Test
    void registeredNumberGetsALoginChallengeThatSupersedesEarlierOnes() {
        when(users.existsByPhone(PHONE)).thenReturn(true);

        ChallengeResponse response = service.requestLogin(LOGIN, IP);

        assertThat(response.expiresIn()).isEqualTo(300);
        verify(requests).supersedeLiveChallenges(PHONE, NOW);
        verify(requests).insert(any(), eq("LOGIN"), eq(PHONE), eq(null), eq(null), eq(IP), eq("PENDING"), eq(NOW),
                eq(NOW.plusSeconds(300)), eq(3), isNull());
        verify(requests).markSent(any(), eq("sid-1"));
    }

    @Test
    void loginSharesTheResendWaitAndIsRefusedBeforeTheDailyCap() {
        when(users.existsByPhone(PHONE)).thenReturn(true);
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(List.of(row(10, 0, false)));
        when(requests.countSmsSince(any())).thenReturn(1000L);

        assertThatThrownBy(() -> service.requestLogin(LOGIN, IP)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.errorCode()).isEqualTo("OTP_RATE_LIMITED");
            assertThat(e.retryAfterSeconds()).isEqualTo(20);
        });
    }

    @Test
    void dailyCapRefusesARegisteredNumberOnly() {
        when(users.existsByPhone(PHONE)).thenReturn(true);
        when(requests.countSmsSince(any())).thenReturn(1000L);

        assertThatThrownBy(() -> service.requestLogin(LOGIN, IP)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.errorCode()).isEqualTo("OTP_UNAVAILABLE");
            assertThat(e.retryAfterSeconds()).isNull();
        });
    }

    @Test
    void loginVerifyUsesTheLoginPurposeAndNeverCreatesAnAccount() {
        when(requests.countTry(eq(CHALLENGE), eq("LOGIN"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, null, null, "SENT", 1, 3)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(3, "Asha", null)));
        when(tokens.openSession(3, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        OtpService.Verified verified = service.verifyLogin(VERIFICATION);

        assertThat(verified.created()).isFalse();
        assertThat(verified.session()).isEqualTo(new SessionResponse("jwt", "Bearer", 900, "refresh", "Asha", null));
        verify(users, never()).insertIfAbsent(anyString(), any(), any(), any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void userRegisteredIsNotPublishedWhenSessionOpeningFails() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.insertIfAbsent(PHONE, "Ravi", "Kumar", NOW)).thenReturn(Optional.of(new UserRow(7, "Ravi", "Kumar")));
        when(tokens.openSession(7, NOW)).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.verifyRegistration(VERIFICATION))
                .isInstanceOf(IllegalStateException.class);
        verify(events, never()).publishEvent(any());
    }

    @Test
    void registerChallengeIsUnknownOnLoginVerify() {
        when(requests.countTry(any(), eq("LOGIN"), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verifyLogin(VERIFICATION)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.errorCode()).isEqualTo("OTP_EXPIRED"));
        verify(provider, never()).check(anyString(), anyString());
    }

    // ----------------------------------------- dev test numbers and circuit breaker (FEAT-013)

    @Test
    void devTestNumberInsertsTestCodeBypassesDailyCapAndOpenBreaker() {
        service = newService(List.of("9876543210"), "246810", true, "twilio-verify");
        when(requests.countSmsSince(any())).thenReturn(1000L);
        when(breaker.isCallPermitted()).thenReturn(false);

        ChallengeResponse response = service.requestRegistration(REG, IP);

        assertThat(response.expiresIn()).isEqualTo(300);
        verify(requests).insert(any(), eq("REGISTER"), eq(PHONE), eq("Ravi"), eq("Kumar"), eq(IP),
                eq("TEST_CODE"), eq(NOW), eq(NOW.plusSeconds(300)), eq(3), isNull());
        verify(provider, never()).start(anyString());
    }

    @Test
    void devTestNumberVerifyComparesLocallyAndNeverCallsProvider() {
        service = newService(List.of("9876543210"), "246810", true, "twilio-verify");
        when(breaker.isCallPermitted()).thenReturn(false);
        when(requests.findOutcome(CHALLENGE)).thenReturn(Optional.of("TEST_CODE"));
        when(requests.countTry(eq(CHALLENGE), eq("REGISTER"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, "Ravi", "Kumar", "TEST_CODE", 1, 3)));
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.insertIfAbsent(PHONE, "Ravi", "Kumar", NOW)).thenReturn(Optional.of(new UserRow(9, "Ravi", "Kumar")));
        when(tokens.openSession(9, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        OtpService.Verified ok = service.verifyRegistration(new ValidVerification(CHALLENGE, "246810"));
        assertThat(ok.created()).isTrue();
        verify(provider, never()).check(anyString(), anyString());

        assertThatThrownBy(() -> service.verifyRegistration(new ValidVerification(CHALLENGE, "111111")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo("INVALID_OTP");
                    assertThat(e.properties()).containsEntry("attemptsLeft", 2);
                });
        verify(provider, never()).check(anyString(), anyString());
    }

    @Test
    void nonTestNumberGets400WhenRealSmsDisabledBeforeLockOrLoginCheck() {
        service = newService(List.of("9999999999"), "246810", false, "twilio-verify");
        when(users.existsByPhone(PHONE)).thenReturn(false);

        assertThatThrownBy(() -> service.requestLogin(LOGIN, IP)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.errorCode()).isEqualTo("NOT_A_TEST_NUMBER");
        });
        verify(requests, never()).lockNumber(anyString());
        verify(requests, never()).findIpRequestTimes(anyString(), any());
        verify(users, never()).existsByPhone(anyString());
    }

    @Test
    void openBreakerRejectsRealNumbersBeforeLockCountsAndVerifyTries() {
        service = newService(List.of("9999999999"), "246810", true, "twilio-verify");
        when(breaker.isCallPermitted()).thenReturn(false);

        assertThatThrownBy(() -> service.requestLogin(LOGIN, IP)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.errorCode()).isEqualTo("OTP_UNAVAILABLE");
            assertThat(e.retryAfterSeconds()).isEqualTo(120L);
            assertThat(e.getMessage()).isEqualTo("Our servers are busy right now. Please try again in 2 minutes.");
        });
        verify(requests, never()).lockNumber(anyString());
        verify(requests, never()).findIpRequestTimes(anyString(), any());

        assertThatThrownBy(() -> service.verifyRegistration(VERIFICATION)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.errorCode()).isEqualTo("OTP_UNAVAILABLE");
            assertThat(e.retryAfterSeconds()).isEqualTo(120L);
        });
        verify(requests, never()).countTry(any(), any(), any());
    }

    // ------------------------------------------------------------ metrics (Grafana)

    private double counted(String name, String... tags) {
        var counter = meters.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void sentCodeIsCountedByPurpose() {
        service.requestRegistration(REG, IP);

        assertThat(counted(AuthMetrics.OTP_REQUESTS, "purpose", "register", "outcome", "sent")).isEqualTo(1);
    }

    @Test
    void refusedRequestIsCountedByItsErrorCode() {
        when(requests.findPhoneRows(eq(PHONE), any())).thenReturn(List.of(row(10, 0, false)));
        refusal();
        when(users.existsByPhone(PHONE)).thenReturn(false);
        catchThrowable(() -> service.requestLogin(LOGIN, IP));

        assertThat(counted(AuthMetrics.OTP_REQUESTS, "purpose", "register", "outcome", "otp_rate_limited"))
                .isEqualTo(1);
        assertThat(counted(AuthMetrics.OTP_REQUESTS, "purpose", "login", "outcome", "phone_not_registered"))
                .isEqualTo(1);
        assertThat(counted(AuthMetrics.OTP_REQUESTS, "outcome", "sent")).isZero();
    }

    @Test
    void providerFailureIsCountedAsSendFailed() {
        when(provider.start(PHONE)).thenThrow(new OtpProviderException("down", null));

        catchThrowable(() -> service.requestRegistration(REG, IP));

        assertThat(counted(AuthMetrics.OTP_REQUESTS, "purpose", "register", "outcome", "otp_send_failed"))
                .isEqualTo(1);
    }

    @Test
    void newAccountCountsARegistrationAndNotALogin() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.insertIfAbsent(PHONE, "Ravi", "Kumar", NOW)).thenReturn(Optional.of(new UserRow(7, "Ravi", "Kumar")));
        when(tokens.openSession(7, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        service.verifyRegistration(VERIFICATION);

        assertThat(counted(AuthMetrics.OTP_VERIFICATIONS, "purpose", "register", "outcome", "approved")).isEqualTo(1);
        assertThat(counted(AuthMetrics.REGISTRATIONS)).isEqualTo(1);
        assertThat(counted(AuthMetrics.LOGINS)).isZero();
    }

    @Test
    void loginVerifyCountsALogin() {
        when(requests.countTry(eq(CHALLENGE), eq("LOGIN"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, null, null, "SENT", 1, 3)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(3, "Asha", null)));
        when(tokens.openSession(3, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        service.verifyLogin(VERIFICATION);

        assertThat(counted(AuthMetrics.OTP_VERIFICATIONS, "purpose", "login", "outcome", "approved")).isEqualTo(1);
        assertThat(counted(AuthMetrics.LOGINS)).isEqualTo(1);
        assertThat(counted(AuthMetrics.REGISTRATIONS)).isZero();
    }

    @Test
    void wrongCodeIsCountedAndNothingElse() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.WRONG);

        verifyFailure();

        assertThat(counted(AuthMetrics.OTP_VERIFICATIONS, "purpose", "register", "outcome", "invalid_otp"))
                .isEqualTo(1);
        assertThat(counted(AuthMetrics.REGISTRATIONS)).isZero();
        assertThat(counted(AuthMetrics.LOGINS)).isZero();
    }

    @Test
    void failedSessionOpeningCountsNoRegistration() {
        challengeLive(1);
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.insertIfAbsent(PHONE, "Ravi", "Kumar", NOW)).thenReturn(Optional.of(new UserRow(7, "Ravi", "Kumar")));
        when(tokens.openSession(7, NOW)).thenThrow(new IllegalStateException("db down"));

        catchThrowable(() -> service.verifyRegistration(VERIFICATION));

        assertThat(counted(AuthMetrics.REGISTRATIONS)).isZero();
        assertThat(counted(AuthMetrics.OTP_VERIFICATIONS, "outcome", "approved")).isZero();
    }

    // ------------------------------------------------------------ FEAT-030 guest token

    @Test
    void aRequestWithAGuestTokenRemembersTheGuestOnTheChallenge() {
        when(provider.start(PHONE)).thenReturn(new StartResult.Sent("sid-1"));

        service.requestRegistration(new ValidRegistration("Ravi", "Kumar", "9876543210"), IP, 7L);

        verify(requests).insert(any(), eq("REGISTER"), eq(PHONE), eq("Ravi"), eq("Kumar"), eq(IP), eq("PENDING"),
                eq(NOW), eq(NOW.plusSeconds(300)), eq(3), eq(7L));
    }

    @Test
    void theGuestOfTheVerifyTokenWinsOverTheRememberedOne() {
        when(requests.countTry(eq(CHALLENGE), eq("REGISTER"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, "Ravi", "Kumar", "SENT", 1, 3, 5L)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(guests.apply(eq(7L), eq("REGISTER"), any(), eq(NOW))).thenReturn(Optional.of(
                new GuestAccounts.Result(new UserRow(7, "Ravi", "Kumar"), true)));
        when(tokens.openSession(7, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        OtpService.Verified verified = service.verifyRegistration(VERIFICATION, 7L);

        assertThat(verified.created()).isTrue();
        verify(guests, never()).apply(eq(5L), any(), any(), any());
        verify(users, never()).insertIfAbsent(anyString(), any(), any(), any());
        // the upgraded guest is a new registration: players with its number get linked (FEAT-021)
        verify(events).publishEvent(new UserRegistered(7, PHONE));
    }

    @Test
    void theRememberedGuestAppliesWhenTheVerifyHasNoToken() {
        when(requests.countTry(eq(CHALLENGE), eq("LOGIN"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, null, null, "SENT", 1, 3, 5L)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(guests.apply(eq(5L), eq("LOGIN"), any(), eq(NOW))).thenReturn(Optional.of(
                new GuestAccounts.Result(new UserRow(3, "Asha", null), false)));
        when(tokens.openSession(3, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        OtpService.Verified verified = service.verifyLogin(VERIFICATION);

        assertThat(verified.created()).isFalse();
        assertThat(verified.session().firstName()).isEqualTo("Asha");
        verify(users, never()).touchLogin(anyString(), any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void aGuestThatNoLongerAppliesFallsBackToThePlainLogin() {
        when(requests.countTry(eq(CHALLENGE), eq("LOGIN"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, null, null, "SENT", 1, 3, 5L)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(guests.apply(eq(5L), eq("LOGIN"), any(), eq(NOW))).thenReturn(Optional.empty());
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(3, "Asha", null)));
        when(tokens.openSession(3, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        assertThat(service.verifyLogin(VERIFICATION).created()).isFalse();
        verify(users).touchLogin(PHONE, NOW);
    }

    @Test
    void withoutAGuestNoGuestLogicRuns() {
        when(requests.countTry(eq(CHALLENGE), eq("LOGIN"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, null, null, "SENT", 1, 3)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(3, "Asha", null)));
        when(tokens.openSession(3, NOW)).thenReturn(new TokenService.Tokens("jwt", 900, "refresh"));

        service.verifyLogin(VERIFICATION, null);

        verify(guests, never()).apply(anyLong(), any(), any(), any());
    }

    @Test
    void aLiveConflictIsCountedAndNoSessionIsOpened() {
        when(requests.countTry(eq(CHALLENGE), eq("LOGIN"), any())).thenReturn(
                Optional.of(new CountedTry(PHONE, null, null, "SENT", 1, 3)));
        when(provider.check(PHONE, "123456")).thenReturn(CheckResult.APPROVED);
        when(requests.consume(CHALLENGE, NOW)).thenReturn(true);
        when(guests.apply(eq(7L), eq("LOGIN"), any(), eq(NOW))).thenThrow(new ApiException(HttpStatus.CONFLICT,
                "GUEST_MERGE_LIVE_CONFLICT", "both live"));

        assertThatThrownBy(() -> service.verifyLogin(VERIFICATION, 7L))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.errorCode()).isEqualTo("GUEST_MERGE_LIVE_CONFLICT"));
        verify(tokens, never()).openSession(anyLong(), any());
        assertThat(counted(AuthMetrics.OTP_VERIFICATIONS, "purpose", "login", "outcome", "guest_merge_live_conflict"))
                .isEqualTo(1);
    }
}
