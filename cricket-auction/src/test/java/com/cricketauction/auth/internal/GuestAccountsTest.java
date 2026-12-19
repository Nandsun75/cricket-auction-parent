package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.GuestMerged;
import com.cricketauction.auth.LiveAuctionOwnership;
import com.cricketauction.auth.internal.OtpRequestRepository.CountedTry;
import com.cricketauction.auth.internal.UserRepository.UserRow;
import com.cricketauction.common.web.ApiException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;

/** FEAT-030 BR-2 to BR-4: upgrade in place, merge into an existing account, LIVE conflict, guest gone. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GuestAccountsTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final String PHONE = "+919876543210";
    private static final long GUEST = 7L;
    private static final long ACCOUNT = 42L;

    @Mock UserRepository users;
    @Mock LiveAuctionOwnership live;
    @Mock ObjectProvider<LiveAuctionOwnership> liveProvider;
    @Mock ApplicationEventPublisher events;

    private GuestAccounts accounts;

    @BeforeEach
    void setUp() {
        when(liveProvider.getIfAvailable()).thenReturn(live);
        accounts = new GuestAccounts(users, liveProvider, events);
    }

    private static CountedTry register() {
        return new CountedTry(PHONE, "Ravi", "Kumar", "SENT", 1, 3, GUEST);
    }

    private static CountedTry login() {
        return new CountedTry(PHONE, null, null, "SENT", 1, 3, GUEST);
    }

    @Test
    void registerWithANewNumberTurnsTheGuestIntoTheRegisteredUserWithTheSameId() {
        when(users.lockGuest(GUEST)).thenReturn(true);
        when(users.upgradeGuest(GUEST, PHONE, "Ravi", "Kumar", NOW))
                .thenReturn(Optional.of(new UserRow(GUEST, "Ravi", "Kumar")));

        var result = accounts.apply(GUEST, OtpService.REGISTER, register(), NOW);

        assertThat(result).hasValueSatisfying(r -> {
            assertThat(r.user().id()).isEqualTo(GUEST);
            assertThat(r.created()).isTrue();
        });
        verify(users, never()).deleteGuest(anyLong());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void registerWithANumberThatHasAnAccountMergesTheGuestIntoIt() {
        when(users.lockGuest(GUEST)).thenReturn(true);
        when(users.upgradeGuest(GUEST, PHONE, "Ravi", "Kumar", NOW)).thenReturn(Optional.empty());
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(ACCOUNT, "Asha", null)));

        var result = accounts.apply(GUEST, OtpService.REGISTER, register(), NOW);

        assertThat(result).hasValueSatisfying(r -> {
            assertThat(r.user().id()).isEqualTo(ACCOUNT);
            assertThat(r.created()).isFalse();
        });
        verify(users).deleteGuest(GUEST);
        verify(events).publishEvent(new GuestMerged(GUEST, ACCOUNT));
    }

    @Test
    void loginMergesTheGuestDeletesItAndPublishesGuestMerged() {
        when(users.lockGuest(GUEST)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(ACCOUNT, "Asha", null)));
        when(live.ownsLiveAuction(GUEST)).thenReturn(true);
        when(live.ownsLiveAuction(ACCOUNT)).thenReturn(false);

        var result = accounts.apply(GUEST, OtpService.LOGIN, login(), NOW);

        assertThat(result).hasValueSatisfying(r -> assertThat(r.user().id()).isEqualTo(ACCOUNT));
        verify(users, never()).upgradeGuest(anyLong(), any(), any(), any(), any());
        verify(users).deleteGuest(GUEST);
        verify(events).publishEvent(new GuestMerged(GUEST, ACCOUNT));
    }

    @Test
    void bothOwningALiveAuctionIs409AndNothingIsDeletedOrPublished() {
        when(users.lockGuest(GUEST)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(ACCOUNT, "Asha", null)));
        when(live.ownsLiveAuction(GUEST)).thenReturn(true);
        when(live.ownsLiveAuction(ACCOUNT)).thenReturn(true);

        assertThatThrownBy(() -> accounts.apply(GUEST, OtpService.LOGIN, login(), NOW))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.errorCode()).isEqualTo("GUEST_MERGE_LIVE_CONFLICT");
                });
        verify(users, never()).deleteGuest(anyLong());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void onlyTheAccountOwningALiveAuctionIsNoConflict() {
        when(users.lockGuest(GUEST)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(ACCOUNT, "Asha", null)));
        when(live.ownsLiveAuction(GUEST)).thenReturn(false);
        when(live.ownsLiveAuction(ACCOUNT)).thenReturn(true);

        assertThat(accounts.apply(GUEST, OtpService.LOGIN, login(), NOW)).isPresent();
        verify(users).deleteGuest(GUEST);
    }

    @Test
    void aGuestThatIsGoneOrAlreadyRegisteredIsIgnored() {
        when(users.lockGuest(GUEST)).thenReturn(false);

        assertThat(accounts.apply(GUEST, OtpService.LOGIN, login(), NOW)).isEmpty();
        verify(users, never()).touchLogin(any(), any());
        verify(users, never()).deleteGuest(anyLong());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void withoutTheAuctionModuleThereIsNoLiveConflict() {
        when(liveProvider.getIfAvailable()).thenReturn(null);
        when(users.lockGuest(GUEST)).thenReturn(true);
        when(users.touchLogin(PHONE, NOW)).thenReturn(Optional.of(new UserRow(ACCOUNT, "Asha", null)));

        assertThat(accounts.apply(GUEST, OtpService.LOGIN, login(), NOW)).isPresent();
    }
}
