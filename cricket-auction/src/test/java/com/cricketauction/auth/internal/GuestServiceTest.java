package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.internal.InputValidator.ValidGuest;
import com.cricketauction.auth.internal.UserRepository.ProfileRow;
import com.cricketauction.auth.internal.UserRepository.UserRow;
import com.cricketauction.common.web.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** FEAT-029 BR-1, BR-2, BR-4, BR-5: guest session, per-IP limit, guest lookup limit and {@code GET /me}. */
@ExtendWith(MockitoExtension.class)
class GuestServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");
    private static final String IP = "203.0.113.7";

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Mock UserRepository users;
    @Mock GuestLimitRepository limits;
    @Mock TokenService tokens;

    private GuestService service;

    @BeforeEach
    void setUp() {
        service = new GuestService(users, limits, tokens, new GuestProperties(5, 50, Duration.ofDays(30)), tx(),
                Clock.fixed(NOW, ZoneOffset.UTC), new AuthMetrics(meters));
    }

    private static TransactionTemplate tx() {
        return new TransactionTemplate(new PlatformTransactionManager() {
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
    }

    private static List<Instant> times(int count, Instant first) {
        List<Instant> times = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            times.add(first.plus(Duration.ofMinutes(i)));
        }
        return times;
    }

    private static ApiException apiException(Throwable thrown) {
        assertThat(thrown).isInstanceOf(ApiException.class);
        return (ApiException) thrown;
    }

    @Test
    void startCreatesAGuestWithAGuestSessionUnderTheIpLock() {
        when(limits.findIpRequestTimes(IP, NOW.minus(Duration.ofDays(1)))).thenReturn(times(4, NOW.minusSeconds(600)));
        when(users.insertGuest("Ravi", null, NOW)).thenReturn(new UserRow(41L, "Ravi", null));
        when(tokens.openSession(41L, true, NOW)).thenReturn(new TokenService.Tokens("access", 900, "refresh"));

        GuestSessionResponse response = service.start(new ValidGuest("Ravi", null), IP);

        assertThat(response).isEqualTo(new GuestSessionResponse("access", "Bearer", 900, "refresh", "Ravi", null,
                true));
        verify(limits).lock("guest-ip:" + IP);
        verify(limits).insertRequest(IP, NOW);
        assertThat(meters.counter(AuthMetrics.GUEST_SESSIONS, "outcome", "ok").count()).isEqualTo(1);
    }

    @Test
    void theSixthGuestSessionFromOneIpInADayIsRefusedWithRetryAfter() {
        Instant oldest = NOW.minus(Duration.ofHours(20));
        when(limits.findIpRequestTimes(IP, NOW.minus(Duration.ofDays(1)))).thenReturn(times(5, oldest));

        ApiException e = apiException(catchThrowable(() -> service.start(new ValidGuest("Ravi", "Kumar"), IP)));

        assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(e.errorCode()).isEqualTo("GUEST_RATE_LIMITED");
        // the oldest of the five leaves the 24-hour window in 4 hours
        assertThat(e.retryAfterSeconds()).isEqualTo(Duration.ofHours(4).toSeconds());
        verify(users, never()).insertGuest(anyString(), any(), any());
        verify(limits, never()).insertRequest(anyString(), any());
        verify(tokens, never()).openSession(anyLong(), anyBoolean(), any());
        assertThat(meters.counter(AuthMetrics.GUEST_SESSIONS, "outcome", "guest_rate_limited").count())
                .isEqualTo(1);
    }

    @Test
    void guestLookupsAreCountedUpToTheDailyLimit() {
        when(limits.findLookupTimes(9L, NOW.minus(Duration.ofDays(1)))).thenReturn(times(49, NOW.minusSeconds(3600)));

        service.countGuestLookup(9L);

        verify(limits).lock("guest-lookup:9");
        verify(limits).insertLookup(9L, NOW);
    }

    @Test
    void theFiftyFirstGuestLookupInADayIsRefused() {
        Instant oldest = NOW.minus(Duration.ofHours(23));
        when(limits.findLookupTimes(9L, NOW.minus(Duration.ofDays(1)))).thenReturn(times(50, oldest));

        ApiException e = apiException(catchThrowable(() -> service.countGuestLookup(9L)));

        assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(e.errorCode()).isEqualTo("LOOKUP_RATE_LIMITED");
        assertThat(e.retryAfterSeconds()).isEqualTo(Duration.ofHours(1).toSeconds());
        verify(limits, never()).insertLookup(anyLong(), any());
    }

    @Test
    void meShowsAGuestWithoutPhoneAndARegisteredUserWithTheirOwnPhone() {
        when(users.findProfile(41L)).thenReturn(Optional.of(new ProfileRow(41L, "Ravi", null, null, true)));
        when(users.findProfile(7L)).thenReturn(Optional.of(
                new ProfileRow(7L, "Asha", "Rao", "+919876543210", false)));

        assertThat(service.me(41L)).isEqualTo(new MeResponse(41L, "Ravi", null, null, true));
        assertThat(service.me(7L)).isEqualTo(new MeResponse(7L, "Asha", "Rao", "+919876543210", false));
    }

    @Test
    void meOfADeletedUserIsUnauthenticated() {
        when(users.findProfile(5L)).thenReturn(Optional.empty());

        ApiException e = apiException(catchThrowable(() -> service.me(5L)));

        assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(e.errorCode()).isEqualTo("UNAUTHENTICATED");
    }
}
