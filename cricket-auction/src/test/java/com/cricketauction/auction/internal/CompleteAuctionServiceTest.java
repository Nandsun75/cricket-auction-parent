package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionCompleted;
import com.cricketauction.auction.AuctionCompleting;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.AuctionTiming;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.common.web.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/** FEAT-010: Complete check order (BR-11), player count & transition (BR-4), and post-commit event. */
@ExtendWith(MockitoExtension.class)
class CompleteAuctionServiceTest {

    private static final Instant SCHEDULED = Instant.parse("2026-12-15T09:00:00Z");
    private static final Instant STARTED = Instant.parse("2026-12-15T09:30:00Z");
    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final long OWNER = 100L;
    private static final long OTHER = 200L;
    private static final String ID = "aB3dE5fG7hJ9";

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Mock
    AuctionRepository repository;
    @Mock
    PlayerCountProvider playerCounts;
    @Mock
    TeamCountProvider teamCounts;
    @Mock
    ApplicationEventPublisher events;

    AuctionService service;

    @BeforeEach
    void setUp() {
        service = new AuctionService(repository, playerCounts, teamCounts, List.of(), events,
                Clock.fixed(NOW, ZoneOffset.UTC), new AuctionMetrics(meters));
    }

    @Test
    void unknownIdIs404() {
        when(repository.lockForComplete(ID)).thenReturn(Optional.empty());

        assertApiError(() -> service.complete(ID, OWNER), 404, "AUCTION_NOT_FOUND");
        verifyNoInteractions(playerCounts, events);
    }

    @Test
    void otherUserIs403BeforeStatusAndBiddingChecks() {
        when(repository.lockForComplete(ID)).thenReturn(Optional.of(row(AuctionStatus.DRAFT, null, null, 0L)));

        assertApiError(() -> service.complete(ID, OTHER), 403, "NOT_AUCTION_OWNER");
        verifyNoInteractions(playerCounts, events);
        verify(repository, never()).markCompleted(anyLong(), any());
    }

    @Test
    void draftAndAlreadyCompletedAreNotCompletableBeforeBiddingCheck() {
        when(repository.lockForComplete(ID)).thenReturn(Optional.of(row(AuctionStatus.DRAFT, null, null, 0L)));
        assertApiError(() -> service.complete(ID, OWNER), 409, "AUCTION_NOT_COMPLETABLE");

        when(repository.lockForComplete(ID))
                .thenReturn(Optional.of(row(AuctionStatus.COMPLETED, STARTED, NOW.minusSeconds(60), 2L)));
        assertApiError(() -> service.complete(ID, OWNER), 409, "AUCTION_NOT_COMPLETABLE");

        verifyNoInteractions(playerCounts, events);
        verify(repository, never()).markCompleted(anyLong(), any());
    }

    @Test
    void activeBiddingIsRejectedBeforeCountingOrCompleting() {
        when(repository.lockForComplete(ID)).thenReturn(Optional.of(row(AuctionStatus.LIVE, STARTED, null, 1L)));
        when(playerCounts.hasPlayerInBidding(1L)).thenReturn(true);

        assertApiError(() -> service.complete(ID, OWNER), 409, "BIDDING_IN_PROGRESS");

        verify(playerCounts, never()).countPlayersWithStatusAvailable(anyLong());
        verify(repository, never()).markCompleted(anyLong(), any());
        verifyNoInteractions(events);
    }

    @Test
    void completesLiveAuctionCountsAvailableMarksPlayersAndPublishesEvents() {
        when(repository.lockForComplete(ID)).thenReturn(Optional.of(row(AuctionStatus.LIVE, STARTED, null, 1L)));
        when(playerCounts.hasPlayerInBidding(1L)).thenReturn(false);
        when(playerCounts.countPlayersWithStatusAvailable(1L)).thenReturn(3);
        when(repository.findById(1L))
                .thenReturn(Optional.of(row(AuctionStatus.COMPLETED, STARTED, NOW, 2L)));
        when(repository.findSlabs(1L)).thenReturn(List.of());

        AuctionResponse response = service.complete(ID, OWNER);

        assertThat(response.status()).isEqualTo(AuctionStatus.COMPLETED);
        assertThat(response.version()).isEqualTo(2L);
        assertThat(response.canManage()).isTrue();
        assertThat(response.timing()).isEqualTo(new AuctionTiming.Completed(SCHEDULED, STARTED, NOW));
        assertThat(response.startReadiness()).isNull();
        assertThat(response.actionItems()).isNull();
        assertThat(response.startedEarly()).isNull();

        InOrder order = inOrder(repository, playerCounts, events);
        order.verify(repository).lockForComplete(ID);
        order.verify(playerCounts).hasPlayerInBidding(1L);
        order.verify(playerCounts).countPlayersWithStatusAvailable(1L);
        order.verify(repository).markCompleted(1L, NOW);
        order.verify(events).publishEvent(new AuctionCompleting(1L, NOW));
        order.verify(events).publishEvent(new AuctionCompleted(1L, STARTED, NOW));
        verifyNoInteractions(teamCounts);
        assertThat(meters.get(AuctionMetrics.LIFECYCLE).tag("event", "completed").counter().count()).isEqualTo(1);
        assertThat(meters.get(AuctionMetrics.DURATION).timer().totalTime(java.util.concurrent.TimeUnit.SECONDS))
                .isEqualTo(java.time.Duration.between(STARTED, NOW).toSeconds());
    }

    private static AuctionRow row(AuctionStatus status, Instant startedAt, Instant completedAt, long version) {
        return new AuctionRow(1L, OWNER, "CPL", ID, SCHEDULED, startedAt, completedAt, status,
                100_000L, 2, 2, 1_000L, 500L, version, SCHEDULED.minusSeconds(3600), NOW.minusSeconds(600));
    }

    private static void assertApiError(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status().value()).isEqualTo(status);
            assertThat(e.errorCode()).isEqualTo(code);
        });
    }
}
