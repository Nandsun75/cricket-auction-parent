package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.common.web.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;

/** FEAT-029 BR-3: a guest owns at most one auction that is not COMPLETED; BR-6 owners for the clean-up. */
@ExtendWith(MockitoExtension.class)
class AuctionServiceGuestTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final long GUEST = 41L;

    @Mock AuctionRepository repository;
    @Mock PlayerCountProvider playerCounts;
    @Mock TeamCountProvider teamCounts;
    @Mock ApplicationEventPublisher events;

    AuctionService service;

    @BeforeEach
    void setUp() {
        service = new AuctionService(repository, playerCounts, teamCounts, List.of(), events,
                Clock.fixed(NOW, ZoneOffset.UTC), new AuctionMetrics(new SimpleMeterRegistry()));
    }

    private static AuctionValidator.ValidAuction valid() {
        AuctionValidator.ValidAuction valid = mock(AuctionValidator.ValidAuction.class);
        when(valid.scheduledStartAt()).thenReturn(NOW.plusSeconds(86_400));
        when(valid.bidSlabs()).thenReturn(List.of());
        return valid;
    }

    @Test
    void aGuestWithoutAnOpenAuctionCreatesOneUnderTheOwnerLock() {
        AuctionValidator.ValidAuction valid = valid();
        when(repository.countNotCompletedByOwner(GUEST)).thenReturn(0);
        when(repository.insert(eq(GUEST), anyString(), eq(valid), any())).thenReturn(5L);
        when(repository.findById(5L)).thenReturn(Optional.of(new AuctionRow(5L, GUEST, "CPL", "gUest5fG7hJ9",
                NOW.plusSeconds(86_400), null, null, AuctionStatus.DRAFT, 100_000L, 4, 5, 1_000L, 500L, 0L, NOW,
                NOW)));

        AuctionResponse created = service.createAsGuest(GUEST, valid);

        assertThat(created.id()).isEqualTo("gUest5fG7hJ9");
        InOrder order = inOrder(repository);
        order.verify(repository).lockOwnerForCreate(GUEST);
        order.verify(repository).countNotCompletedByOwner(GUEST);
        order.verify(repository).insert(eq(GUEST), anyString(), eq(valid), any());
    }

    @Test
    void aGuestWithADraftOrLiveAuctionGets409GuestAuctionLimit() {
        when(repository.countNotCompletedByOwner(GUEST)).thenReturn(1);

        Throwable thrown = catchThrowable(() -> service.createAsGuest(GUEST,
                mock(AuctionValidator.ValidAuction.class)));

        assertThat(thrown).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.errorCode()).isEqualTo("GUEST_AUCTION_LIMIT");
        });
        verify(repository).lockOwnerForCreate(GUEST);
        verify(repository, never()).insert(anyLong(), anyString(), any(), any());
    }

    @Test
    void aRegisteredCreateDoesNotCheckTheGuestLimit() {
        AuctionValidator.ValidAuction valid = valid();
        when(repository.insert(eq(7L), anyString(), eq(valid), any())).thenReturn(6L);
        when(repository.findById(6L)).thenReturn(Optional.of(new AuctionRow(6L, 7L, "CPL", "rEgd5fG7hJ9x",
                NOW.plusSeconds(86_400), null, null, AuctionStatus.DRAFT, 100_000L, 4, 5, 1_000L, 500L, 0L, NOW,
                NOW)));

        service.create(7L, valid);

        verify(repository, never()).lockOwnerForCreate(anyLong());
        verify(repository, never()).countNotCompletedByOwner(anyLong());
    }

    @Test
    void ownershipProviderReturnsTheOwnersAmongTheGivenUsers() {
        when(repository.findOwnersAmong(List.of(1L, 2L, 3L))).thenReturn(Set.of(2L));

        assertThat(new AuctionOwnershipProvider(repository).ownersWithAuctions(List.of(1L, 2L, 3L)))
                .containsExactly(2L);
    }
}
