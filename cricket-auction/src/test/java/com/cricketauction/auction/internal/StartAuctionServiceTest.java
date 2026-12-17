package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionStarted;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.AuctionTiming;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/** FEAT-008: Start check order (BR-10), violations (BR-4, BR-5) and the LIVE transition (BR-6). */
@ExtendWith(MockitoExtension.class)
class StartAuctionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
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
        when(repository.lockForStart(ID)).thenReturn(Optional.empty());

        assertApiError(() -> service.start(ID, OWNER), 404, "AUCTION_NOT_FOUND");
    }

    @Test
    void otherUserIs403BeforeTheStatusCheck() {
        when(repository.lockForStart(ID)).thenReturn(Optional.of(draft(NOW.plusSeconds(3_600))));

        assertApiError(() -> service.start(ID, OTHER), 403, "NOT_AUCTION_OWNER");
        verify(repository, never()).findLivePublicIdByOwner(anyLong());
        verifyNoInteractions(teamCounts, playerCounts);
    }

    @Test
    void liveAuctionIsNotStartableBeforeTheOneLiveRule() {
        AuctionRow live = row(AuctionStatus.LIVE, NOW.plusSeconds(3_600), NOW.minusSeconds(60));
        when(repository.lockForStart(ID)).thenReturn(Optional.of(live));

        assertApiError(() -> service.start(ID, OWNER), 409, "AUCTION_NOT_STARTABLE");
        verify(repository, never()).findLivePublicIdByOwner(anyLong());
    }

    @Test
    void ownerWithAnotherLiveAuctionGetsItsIdBeforeTheBulkCheck() {
        when(repository.lockForStart(ID)).thenReturn(Optional.of(draft(NOW.plusSeconds(3_600))));
        when(repository.findLivePublicIdByOwner(OWNER)).thenReturn(Optional.of("liVe5fG7hJ9x"));

        ApiException error = assertApiError(() -> service.start(ID, OWNER), 409, "OWNER_HAS_LIVE_AUCTION");
        assertThat(error.properties()).containsEntry("liveAuctionId", "liVe5fG7hJ9x");
        verifyNoInteractions(playerCounts, teamCounts);
    }

    @Test
    void runningBulkUploadIsRefusedBeforeTheCounts() {
        when(repository.lockForStart(ID)).thenReturn(Optional.of(draft(NOW.plusSeconds(3_600))));
        when(repository.findLivePublicIdByOwner(OWNER)).thenReturn(Optional.empty());
        when(playerCounts.isBulkUploadRunning(1L)).thenReturn(true);

        assertApiError(() -> service.start(ID, OWNER), 409, "BULK_UPLOAD_IN_PROGRESS");
        verifyNoInteractions(teamCounts);
        verify(playerCounts, never()).countAvailablePlayers(anyLong());
    }

    @Test
    void violationsAreReturnedInOrderWithTheFirstDetailAndTheAuctionStaysDraft() {
        // FEAT-008 AC-2: 3 teams (one PENDING), m = 4, M = 5, 12 players
        when(repository.lockForStart(ID)).thenReturn(Optional.of(draft(NOW.plusSeconds(3_600))));
        when(repository.findLivePublicIdByOwner(OWNER)).thenReturn(Optional.empty());
        when(teamCounts.ownerStatusCounts(1L)).thenReturn(new OwnerStatusCounts(2, 1, 0));
        when(playerCounts.countAvailablePlayers(1L)).thenReturn(12);

        ApiException error = assertApiError(() -> service.start(ID, OWNER), 409, "START_PRECONDITIONS_NOT_MET");

        assertThat(error.getMessage()).isEqualTo("Auction can't be started: 1 team owner(s) have not accepted");
        assertThat(error.properties().get("violations")).isEqualTo(List.of(
                new StartViolation.TeamOwnersNotAccepted(1, 0),
                new StartViolation.NotEnoughPlayers(3, 12, 14, 2, 2, null, null)));
        verify(repository, never()).markLive(anyLong(), any());
        verifyNoInteractions(events);
        assertThat(meters.get(AuctionMetrics.LIFECYCLE).tag("event", "started").counter().count()).isZero();
    }

    @Test
    void earlyStartGoesLiveWithStartedEarlyAndPublishesAuctionStarted() {
        Instant scheduled = NOW.plusSeconds(3_600);
        eligible(draft(scheduled));
        when(repository.markLive(1L, NOW)).thenReturn(true);
        when(repository.findById(1L)).thenReturn(Optional.of(row(AuctionStatus.LIVE, scheduled, NOW)));
        when(repository.findSlabs(1L)).thenReturn(List.of());

        AuctionResponse response = service.start(ID, OWNER);

        assertThat(response.status()).isEqualTo(AuctionStatus.LIVE);
        assertThat(response.timing()).isEqualTo(new AuctionTiming.Live(scheduled, NOW));
        assertThat(response.startedEarly()).isTrue();
        assertThat(response.canManage()).isTrue();
        assertThat(response.version()).isEqualTo(1L);
        assertThat(response.startReadiness()).isNull();
        assertThat(response.actionItems()).isNull();
        verify(events).publishEvent(new AuctionStarted(1L, scheduled, NOW, true));
        assertThat(meters.get(AuctionMetrics.LIFECYCLE).tag("event", "started").counter().count()).isEqualTo(1);
        assertThat(meters.get(AuctionMetrics.STARTED_EARLY).counter().count()).isEqualTo(1);
    }

    @Test
    void lateStartIsNotEarly() {
        Instant scheduled = NOW.minusSeconds(600);
        eligible(draft(scheduled));
        when(repository.markLive(1L, NOW)).thenReturn(true);
        when(repository.findById(1L)).thenReturn(Optional.of(row(AuctionStatus.LIVE, scheduled, NOW)));
        when(repository.findSlabs(1L)).thenReturn(List.of());

        assertThat(service.start(ID, OWNER).startedEarly()).isFalse();
        verify(events).publishEvent(new AuctionStarted(1L, scheduled, NOW, false));
        assertThat(meters.get(AuctionMetrics.LIFECYCLE).tag("event", "started").counter().count()).isEqualTo(1);
        assertThat(meters.get(AuctionMetrics.STARTED_EARLY).counter().count()).isZero();
    }

    @Test
    void aConcurrentStartOfAnotherAuctionMapsTheUniqueIndexToOwnerHasLiveAuction() {
        eligible(draft(NOW.plusSeconds(3_600)));
        when(repository.markLive(1L, NOW)).thenReturn(false);
        when(repository.findLivePublicIdByOwner(OWNER))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of("liVe5fG7hJ9x"));

        ApiException error = assertApiError(() -> service.start(ID, OWNER), 409, "OWNER_HAS_LIVE_AUCTION");

        assertThat(error.properties()).containsEntry("liveAuctionId", "liVe5fG7hJ9x");
        verifyNoInteractions(events);
    }

    private void eligible(AuctionRow draft) {
        when(repository.lockForStart(ID)).thenReturn(Optional.of(draft));
        when(repository.findLivePublicIdByOwner(OWNER)).thenReturn(Optional.empty());
        when(teamCounts.ownerStatusCounts(1L)).thenReturn(new OwnerStatusCounts(3, 0, 0));
        when(playerCounts.countAvailablePlayers(1L)).thenReturn(14);
    }

    private static AuctionRow draft(Instant scheduled) {
        return row(AuctionStatus.DRAFT, scheduled, null);
    }

    private static AuctionRow row(AuctionStatus status, Instant scheduled, Instant startedAt) {
        long version = status == AuctionStatus.DRAFT ? 0L : 1L;
        return new AuctionRow(1L, OWNER, "CPL", ID, scheduled, startedAt, null, status,
                100_000L, 4, 5, 1_000L, 500L, version, NOW, NOW);
    }

    private static ApiException assertApiError(Runnable action, int status, String code) {
        ApiException[] caught = new ApiException[1];
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status().value()).isEqualTo(status);
            assertThat(e.errorCode()).isEqualTo(code);
            caught[0] = e;
        });
        return caught[0];
    }
}
