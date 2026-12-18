package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.AuctionOwnership;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** FEAT-029 BR-6: inactive guests without an auction are deleted; owners and other pods' runs are left alone. */
@ExtendWith(MockitoExtension.class)
class GuestCleanupJobTest {

    private static final Instant NOW = Instant.parse("2026-12-18T03:30:00Z");
    private static final Instant SINCE = NOW.minus(Duration.ofDays(30));

    @Mock UserRepository users;
    @Mock GuestLimitRepository limits;
    @Mock AuctionOwnership ownership;
    @Mock ObjectProvider<AuctionOwnership> provider;

    private GuestCleanupJob job() {
        return new GuestCleanupJob(users, limits, provider, new GuestProperties(5, 50, Duration.ofDays(30)), tx(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void deletesInactiveGuestsExceptAuctionOwners() {
        when(provider.getIfAvailable()).thenReturn(ownership);
        when(limits.tryLock("guest-cleanup")).thenReturn(true);
        when(users.findInactiveGuestIds(SINCE, 0L, GuestCleanupJob.BATCH)).thenReturn(List.of(1L, 2L, 3L));
        when(ownership.ownersWithAuctions(List.of(1L, 2L, 3L))).thenReturn(Set.of(2L));
        when(users.deleteInactiveGuests(List.of(1L, 3L), SINCE)).thenReturn(2);

        assertThat(job().run()).isEqualTo(2);
        verify(limits).deleteOlderThan(eq(NOW.minus(Duration.ofDays(1))), anyInt());
    }

    @Test
    void pagesPastAFullBatchOfAuctionOwners() {
        List<Long> owners = LongStream.rangeClosed(1, GuestCleanupJob.BATCH).boxed().toList();
        when(provider.getIfAvailable()).thenReturn(ownership);
        when(limits.tryLock("guest-cleanup")).thenReturn(true);
        when(users.findInactiveGuestIds(SINCE, 0L, GuestCleanupJob.BATCH)).thenReturn(owners);
        when(ownership.ownersWithAuctions(owners)).thenReturn(Set.copyOf(owners));
        when(users.findInactiveGuestIds(SINCE, (long) GuestCleanupJob.BATCH, GuestCleanupJob.BATCH))
                .thenReturn(List.of(900L));
        when(ownership.ownersWithAuctions(List.of(900L))).thenReturn(Set.of());
        when(users.deleteInactiveGuests(List.of(), SINCE)).thenReturn(0);
        when(users.deleteInactiveGuests(List.of(900L), SINCE)).thenReturn(1);

        assertThat(job().run()).isEqualTo(1);
    }

    @Test
    void doesNothingWhenAnotherPodRunsIt() {
        when(provider.getIfAvailable()).thenReturn(ownership);
        when(limits.tryLock("guest-cleanup")).thenReturn(false);

        assertThat(job().run()).isZero();
        verify(users, never()).findInactiveGuestIds(any(), anyLong(), anyInt());
        verify(users, never()).deleteInactiveGuests(anyCollection(), any());
    }

    @Test
    void deletesNobodyWithoutTheAuctionModule() {
        when(provider.getIfAvailable()).thenReturn(null);

        assertThat(job().run()).isZero();
        verifyNoInteractions(users, limits);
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
}
