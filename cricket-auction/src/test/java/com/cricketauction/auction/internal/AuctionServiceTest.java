package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ParticipationProvider;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import com.cricketauction.auction.TeamParticipation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/** FEAT-017 BR-10..BR-12: start readiness and action items on the auction GET and list. */
@ExtendWith(MockitoExtension.class)
class AuctionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
    private static final long AUCTIONEER = 100L;
    private static final long OWNER1 = 201L;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Mock
    AuctionRepository repository;
    @Mock
    PlayerCountProvider playerCounts;
    @Mock
    TeamCountProvider teamCounts;
    @Mock
    ParticipationProvider participations;
    @Mock
    ApplicationEventPublisher events;

    AuctionService service;

    @BeforeEach
    void setUp() {
        service = new AuctionService(repository, playerCounts, teamCounts, List.of(participations), events,
                Clock.fixed(NOW, ZoneOffset.UTC), new AuctionMetrics(meters));
    }

    @Test
    void draftGetCarriesStartReadinessForEveryoneAndActionItemsOnlyForTheAuctioneer() {
        AuctionRow row = row(1L, "aB3dE5fG7hJ9", AuctionStatus.DRAFT);
        when(repository.findByPublicId("aB3dE5fG7hJ9")).thenReturn(Optional.of(row));
        when(repository.findSlabs(1L)).thenReturn(List.of());
        when(teamCounts.ownerStatusCounts(1L)).thenReturn(new OwnerStatusCounts(1, 1, 1));
        when(playerCounts.countAvailablePlayers(1L)).thenReturn(12);

        AuctionResponse forAuctioneer = service.get("aB3dE5fG7hJ9", AUCTIONEER);
        assertThat(forAuctioneer.startReadiness()).isEqualTo(new StartReadiness(3, 12, 14, 1, 1, 1, false));
        assertThat(forAuctioneer.actionItems()).extracting(ActionItem::code).containsExactly(
                ActionItem.Code.OWNERS_PENDING, ActionItem.Code.OWNERS_REJECTED, ActionItem.Code.ADD_PLAYERS);

        for (Long other : new Long[] {OWNER1, null}) {
            AuctionResponse response = service.get("aB3dE5fG7hJ9", other);
            assertThat(response.startReadiness()).isEqualTo(new StartReadiness(3, 12, 14, 1, 1, 1, false));
            assertThat(response.actionItems()).isNull();
        }
    }

    @Test
    void liveGetHasNoStartReadinessNorActionItemsAndCountsNothing() {
        AuctionRow row = row(2L, "liVe5fG7hJ9x", AuctionStatus.LIVE);
        when(repository.findByPublicId("liVe5fG7hJ9x")).thenReturn(Optional.of(row));
        when(repository.findSlabs(2L)).thenReturn(List.of());

        AuctionResponse response = service.get("liVe5fG7hJ9x", AUCTIONEER);

        assertThat(response.startReadiness()).isNull();
        assertThat(response.actionItems()).isNull();
        verifyNoInteractions(teamCounts, playerCounts);
    }

    @Test
    void listMakesOneBatchCallPerProviderForThePageAndOnlyOwnedDraftsGetActionItems() {
        AuctionRow ownedDraft1 = row(11L, "ownedDraft01", AuctionStatus.DRAFT);
        AuctionRow ownedDraft2 = row(12L, "ownedDraft02", AuctionStatus.DRAFT);
        AuctionRow ownedLive = row(13L, "ownedLive001", AuctionStatus.LIVE);
        AuctionRow invitedDraft = new AuctionRow(14L, 999L, "Other", "invitedDraft", NOW.plusSeconds(3_600), null,
                null, AuctionStatus.DRAFT, 100_000L, 4, 5, 1_000L, 500L, 0L, NOW, NOW);
        when(participations.participations(AUCTIONEER)).thenReturn(List.of(new AuctionParticipation(
                14L, ParticipationRole.TEAM_OWNER, new TeamParticipation(7L, "Hawks", "PENDING"))));
        when(repository.countMatching(eq(AUCTIONEER), anyBoolean(), anyCollection(), any())).thenReturn(4L);
        when(repository.findPage(eq(AUCTIONEER), anyBoolean(), anyCollection(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(ownedLive, ownedDraft1, ownedDraft2, invitedDraft));
        when(teamCounts.ownerStatusCountsByAuction(anyCollection())).thenReturn(Map.of(
                11L, new OwnerStatusCounts(3, 0, 0),
                12L, new OwnerStatusCounts(0, 1, 0)));
        when(playerCounts.countAvailablePlayersByAuction(anyCollection())).thenReturn(Map.of(11L, 14));

        AuctionPageResponse page = service.list(AUCTIONEER,
                new AuctionValidator.ListQuery(Set.of(), Set.of(), 0, 20));

        assertThat(page.items()).extracting(AuctionListItem::id)
                .containsExactly("ownedLive001", "ownedDraft01", "ownedDraft02", "invitedDraft");
        assertThat(page.items().get(0).actionItems()).isNull();
        assertThat(page.items().get(1).actionItems()).isEmpty();
        assertThat(page.items().get(2).actionItems()).containsExactly(
                new ActionItem(ActionItem.Code.ADD_TEAMS, 1, "Add 1 more team(s)"),
                new ActionItem(ActionItem.Code.OWNERS_PENDING, 1, "1 team owner(s) haven't accepted yet"));
        AuctionListItem invited = page.items().get(3);
        assertThat(invited.actionItems()).isNull();
        assertThat(invited.canManage()).isFalse();
        assertThat(invited.myRoles()).containsExactly(ParticipationRole.TEAM_OWNER);
        assertThat(invited.myTeam()).isEqualTo(new TeamParticipation(7L, "Hawks", "PENDING"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(teamCounts, times(1)).ownerStatusCountsByAuction(ids.capture());
        assertThat(ids.getValue()).containsExactlyInAnyOrder(11L, 12L);
        verify(playerCounts, times(1)).countAvailablePlayersByAuction(anyCollection());
        verify(teamCounts, never()).ownerStatusCounts(anyLong());
        verify(playerCounts, never()).countAvailablePlayers(anyLong());
    }

    @Test
    void listWithoutOwnedDraftsMakesNoCountCalls() {
        AuctionRow invitedDraft = new AuctionRow(14L, 999L, "Other", "invitedDraft", NOW.plusSeconds(3_600), null,
                null, AuctionStatus.DRAFT, 100_000L, 4, 5, 1_000L, 500L, 0L, NOW, NOW);
        when(participations.participations(OWNER1)).thenReturn(List.of(new AuctionParticipation(
                14L, ParticipationRole.TEAM_OWNER, new TeamParticipation(7L, "Hawks", "REJECTED"))));
        when(repository.countMatching(eq(OWNER1), anyBoolean(), anyCollection(), any())).thenReturn(1L);
        when(repository.findPage(eq(OWNER1), anyBoolean(), anyCollection(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(invitedDraft));

        AuctionPageResponse page = service.list(OWNER1,
                new AuctionValidator.ListQuery(Set.of(), Set.of(ParticipationRole.TEAM_OWNER), 0, 20));

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.actionItems()).isNull();
            assertThat(item.myTeam().ownerStatus()).isEqualTo("REJECTED");
        });
        verifyNoInteractions(teamCounts, playerCounts);
    }

    private static AuctionRow row(long id, String publicId, AuctionStatus status) {
        return new AuctionRow(id, AUCTIONEER, "CPL", publicId, NOW.plusSeconds(86_400),
                status == AuctionStatus.DRAFT ? null : NOW, null, status,
                100_000L, 4, 5, 1_000L, 500L, 0L, NOW, NOW);
    }
}
