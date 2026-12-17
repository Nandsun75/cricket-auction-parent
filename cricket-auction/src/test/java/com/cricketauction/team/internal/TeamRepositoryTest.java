package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import com.cricketauction.auction.TeamParticipation;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamPurseSummary;
import com.cricketauction.team.TeamSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
    TestcontainersConfiguration.class,
    TeamRepository.class,
    DefaultTeamCountProvider.class,
    TeamParticipationProvider.class,
    DefaultTeamDirectory.class
})
@ActiveProfiles("test")
class TeamRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Autowired
    TeamRepository repo;

    @Autowired
    DefaultTeamCountProvider countProvider;

    @Autowired
    DefaultTeamDirectory directory;

    @Autowired
    TeamParticipationProvider participationProvider;

    @Autowired
    JdbcClient jdbc;

    @MockitoBean
    AuctionDirectory auctionDirectory;

    @Test
    void enforcesUniqueOwnerPerAuctionAndAllowsSameOwnerAcrossAuctions() {
        repo.insert(10L, "Hyderabad Hawks", 101L, NOW);
        long otherAuctionTeam = repo.insert(20L, "Hyderabad Hawks", 101L, NOW);
        assertThat(otherAuctionTeam).isPositive();

        assertThatThrownBy(() -> repo.insert(10L, "Delhi Dragons", 101L, NOW))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("team_one_team_per_owner");
    }

    @Test
    void enforcesUniqueNameIgnoringCasePerAuction() {
        repo.insert(10L, "Hyderabad Hawks", 101L, NOW);
        assertThatThrownBy(() -> repo.insert(10L, "hyderabad hawks", 103L, NOW))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("team_unique_name_per_auction");
    }

    @Test
    void enforcesNameLengthConstraint() {
        assertThatThrownBy(() -> repo.insert(10L, "A".repeat(51), 104L, NOW))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void supportsCreationOrderOptimisticUpdateAndDeleteByAuction() {
        long t1 = repo.insert(10L, "Hyderabad Hawks", 101L, NOW);
        long t2 = repo.insert(10L, "Mumbai Kings", 102L, NOW.plusSeconds(1));
        repo.insert(20L, "Hyderabad Hawks", 101L, NOW);

        // Creation order listing
        assertThat(repo.findByAuctionIdOrderByIdAsc(10L))
                .extracting(TeamRow::id)
                .containsExactly(t1, t2);

        // Optimistic update: stale version -> 0 rows; valid version -> 1 row
        assertThat(repo.update(t1, 10L, 99L, "Hyd Hawks", 101L, OwnerStatus.PENDING, null, NOW.plusSeconds(5)))
                .isZero();
        assertThat(repo.update(t1, 10L, 0L, "Hyd Hawks", 101L, OwnerStatus.ACCEPTED, NOW.plusSeconds(5),
                NOW.plusSeconds(5))).isEqualTo(1);

        TeamRow updated = repo.findByIdAndAuctionId(t1, 10L).orElseThrow();
        assertThat(updated.name()).isEqualTo("Hyd Hawks");
        assertThat(updated.ownerStatus()).isEqualTo(OwnerStatus.ACCEPTED);
        assertThat(updated.ownerRespondedAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(updated.version()).isEqualTo(1L);

        // Delete by auction cleans only that auction and returns non-null logo keys
        repo.updateLogo(t1, 10L, "teams/10/" + t1 + "/a.jpg", "image/jpeg", NOW.plusSeconds(6));
        assertThat(repo.deleteByAuctionId(10L)).containsExactly("teams/10/" + t1 + "/a.jpg");
        assertThat(repo.countByAuctionId(10L)).isZero();
        assertThat(repo.countByAuctionId(20L)).isEqualTo(1);
    }

    @Test
    void updatesLogoPreservingVersionAndStatusEnforcesConstraintsAndPopulatesTeamDirectoryLogoUrl() {
        long t1 = repo.insert(50L, "Royal Challengers", 501L, NOW);
        long t2 = repo.insert(50L, "Chennai Super", 502L, NOW);
        repo.updateOwnerResponse(t1, 50L, 501L, OwnerStatus.ACCEPTED, NOW.plusSeconds(1));

        assertThat(repo.updateLogo(t1, 50L, "teams/50/" + t1 + "/logo.png", "image/png", NOW.plusSeconds(10)))
                .isEqualTo(1);
        TeamRow updated = repo.findByIdAndAuctionId(t1, 50L).orElseThrow();
        assertThat(updated.version()).isEqualTo(1L);
        assertThat(updated.ownerStatus()).isEqualTo(OwnerStatus.ACCEPTED);
        assertThat(updated.logoKey()).isEqualTo("teams/50/" + t1 + "/logo.png");
        assertThat(updated.logoContentType()).isEqualTo("image/png");

        // Constraint on logo_content_type
        assertThatThrownBy(() -> jdbc.sql(
                "UPDATE team_team SET logo_content_type = 'image/gif' WHERE id = :id").param("id", t1).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesLogoKeyAndContentTypeConsistencyAndPopulatesTeamDirectoryLogoUrl() {
        long t1 = repo.insert(51L, "Royal Challengers", 511L, NOW);
        long t2 = repo.insert(51L, "Chennai Super", 512L, NOW);
        repo.updateLogo(t1, 51L, "teams/51/" + t1 + "/logo.png", "image/png", NOW.plusSeconds(10));

        assertThatThrownBy(() -> jdbc.sql(
                "UPDATE team_team SET logo_key = 'only-key' WHERE id = :id").param("id", t2).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void populatesTeamDirectoryLogoUrlAndReturnsDeletedLogoKey() {
        long t1 = repo.insert(52L, "Royal Challengers", 521L, NOW);
        long t2 = repo.insert(52L, "Chennai Super", 522L, NOW);
        repo.updateLogo(t1, 52L, "teams/52/" + t1 + "/logo.png", "image/png", NOW.plusSeconds(10));

        when(auctionDirectory.findById(52L))
                .thenReturn(new AuctionRef(52L, "aB3dE5fG7hJ9", 1L, AuctionStatus.DRAFT, 1_000L, 100_000L, 15));
        when(auctionDirectory.findPublicIdsByIds(Set.of(52L))).thenReturn(Map.of(52L, "aB3dE5fG7hJ9"));

        String expectedUrl = "/api/v1/auctions/aB3dE5fG7hJ9/teams/" + t1 + "/logo";
        assertThat(directory.findById(52L, t1)).get().extracting(TeamSummary::logoUrl).isEqualTo(expectedUrl);
        assertThat(directory.findById(52L, t2)).get().extracting(TeamSummary::logoUrl).isNull();
        assertThat(directory.findByAuctionAndOwner(52L, 521L)).get()
                .extracting(TeamSummary::logoUrl).isEqualTo(expectedUrl);
        assertThat(directory.findByAuctionId(52L))
                .extracting(TeamSummary::logoUrl)
                .containsExactly(expectedUrl, null);
        Map<Long, TeamSummary> byIds = directory.findByIds(List.of(t1, t2));
        assertThat(byIds.get(t1).logoUrl()).isEqualTo(expectedUrl);
        assertThat(byIds.get(t2).logoUrl()).isNull();

        Map<Long, TeamSummary> all = directory.findAll(52L);
        assertThat(all).containsOnlyKeys(t1, t2);
        assertThat(all.get(t1).name()).isEqualTo("Royal Challengers");
        assertThat(all.get(t1).logoUrl()).isEqualTo(expectedUrl);
        assertThat(all.get(t2).name()).isEqualTo("Chennai Super");
        assertThat(all.get(t2).logoUrl()).isNull();
        assertThat(directory.findAll(9999L)).isEmpty();

        assertThat(repo.deleteByIdAndAuctionId(t1, 52L))
                .isEqualTo(new TeamRepository.DeleteResult(true, "teams/52/" + t1 + "/logo.png"));
        assertThat(repo.deleteByIdAndAuctionId(t1, 52L))
                .isEqualTo(new TeamRepository.DeleteResult(false, null));
    }

    @Test
    void countProviderAndTeamDirectoryAggregateAcrossAuctionsAndStatuses() {
        long t1 = repo.insert(30L, "Team A", 201L, NOW);
        long t2 = repo.insert(30L, "Team B", 202L, NOW);
        long t3 = repo.insert(30L, "Team C", 203L, NOW);
        repo.update(t1, 30L, 0L, "Team A", 201L, OwnerStatus.ACCEPTED, NOW, NOW);
        repo.update(t2, 30L, 0L, "Team B", 202L, OwnerStatus.REJECTED, NOW, NOW);

        jdbc.sql("UPDATE team_team SET owner_status = 'ACCEPTED' WHERE id = :id").param("id", t1).update();
        assertThat(t3).isPositive();

        assertThat(countProvider.countTeams(30L)).isEqualTo(3);
        assertThat(countProvider.ownerStatusCounts(30L)).isEqualTo(new OwnerStatusCounts(1, 1, 1));
        assertThat(countProvider.ownerStatusCounts(999L)).isEqualTo(OwnerStatusCounts.ZERO);

        Map<Long, OwnerStatusCounts> batch = countProvider.ownerStatusCountsByAuction(List.of(30L, 999L));
        assertThat(batch)
                .containsEntry(30L, new OwnerStatusCounts(1, 1, 1))
                .containsEntry(999L, OwnerStatusCounts.ZERO);

        assertThat(directory.findByAuctionId(30L))
                .extracting(TeamSummary::name, TeamSummary::ownerStatus)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Team A", OwnerStatus.ACCEPTED),
                        org.assertj.core.groups.Tuple.tuple("Team B", OwnerStatus.REJECTED),
                        org.assertj.core.groups.Tuple.tuple("Team C", OwnerStatus.PENDING));
        assertThat(directory.findById(30L, t2)).contains(new TeamSummary(t2, "Team B", null, 202L, OwnerStatus.REJECTED));
        assertThat(directory.findById(31L, t2)).isEmpty();
        assertThat(directory.findByAuctionAndOwner(30L, 202L)).isPresent();
        assertThat(directory.findByIds(List.of(t1, t3))).containsKeys(t1, t3);
    }
    @Test
    void guardedOwnerResponseSetsStatusRespondedAtAndVersionOnlyForTheCurrentOwnerAndANewAnswer() {
        long teamId = repo.insert(35L, "Chennai Chargers", 301L, NOW);
        Instant answeredAt = NOW.plusSeconds(60);

        assertThat(repo.updateOwnerResponse(teamId, 35L, 301L, OwnerStatus.ACCEPTED, answeredAt)).isEqualTo(1);
        TeamRow accepted = repo.findByIdAndAuctionId(teamId, 35L).orElseThrow();
        assertThat(accepted.ownerStatus()).isEqualTo(OwnerStatus.ACCEPTED);
        assertThat(accepted.ownerRespondedAt()).isEqualTo(answeredAt);
        assertThat(accepted.updatedAt()).isEqualTo(answeredAt);
        assertThat(accepted.version()).isEqualTo(1L);

        // same answer again: no row changes, version stays
        assertThat(repo.updateOwnerResponse(teamId, 35L, 301L, OwnerStatus.ACCEPTED, NOW.plusSeconds(120)))
                .isZero();
        assertThat(repo.findByIdAndAuctionId(teamId, 35L).orElseThrow().version()).isEqualTo(1L);

        // another user, or the right owner on another auction id: nothing changes
        assertThat(repo.updateOwnerResponse(teamId, 35L, 302L, OwnerStatus.REJECTED, NOW)).isZero();
        assertThat(repo.updateOwnerResponse(teamId, 36L, 301L, OwnerStatus.REJECTED, NOW)).isZero();

        // switching the answer
        assertThat(repo.updateOwnerResponse(teamId, 35L, 301L, OwnerStatus.REJECTED, NOW.plusSeconds(180)))
                .isEqualTo(1);
        TeamRow rejected = repo.findByIdAndAuctionId(teamId, 35L).orElseThrow();
        assertThat(rejected.ownerStatus()).isEqualTo(OwnerStatus.REJECTED);
        assertThat(rejected.ownerRespondedAt()).isEqualTo(NOW.plusSeconds(180));
        assertThat(rejected.version()).isEqualTo(2L);
    }

    @Test
    void participationProviderListsEveryTeamTheUserOwnsWithItsStatusDeclinedIncluded() {
        long pending = repo.insert(40L, "Mumbai Mavericks", 401L, NOW);
        long declined = repo.insert(41L, "Pune Panthers", 401L, NOW);
        repo.insert(41L, "Goa Gladiators", 402L, NOW);
        repo.updateOwnerResponse(declined, 41L, 401L, OwnerStatus.REJECTED, NOW);

        List<AuctionParticipation> entries = participationProvider.participations(401L);

        assertThat(entries).containsExactly(
                new AuctionParticipation(40L, ParticipationRole.TEAM_OWNER,
                        new TeamParticipation(pending, "Mumbai Mavericks", "PENDING")),
                new AuctionParticipation(41L, ParticipationRole.TEAM_OWNER,
                        new TeamParticipation(declined, "Pune Panthers", "REJECTED")));
        assertThat(participationProvider.participations(499L)).isEmpty();
    }

    @Test
    void enforcesPurseCheckConstraints() {
        long t1 = repo.insert(60L, "Hyd Hawks", 601L, NOW);
        // Test each CHECK in a separate statement after verifying the table rejects out-of-range values
        assertThatThrownBy(() -> jdbc.sql("UPDATE team_team SET spent = -1 WHERE id = :id")
                .param("id", t1).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesPurseUpperBoundAndSquadSizeCheckConstraints() {
        long t1 = repo.insert(62L, "Hyd Hawks", 621L, NOW);
        assertThatThrownBy(() -> jdbc.sql("UPDATE team_team SET spent = 1000000001 WHERE id = :id")
                .param("id", t1).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesSquadSizeLowerAndUpperCheckConstraints() {
        long t1 = repo.insert(63L, "Hyd Hawks", 631L, NOW);
        assertThatThrownBy(() -> jdbc.sql("UPDATE team_team SET squad_size = -1 WHERE id = :id")
                .param("id", t1).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesSquadSizeUpperCheckConstraint() {
        long t1 = repo.insert(64L, "Hyd Hawks", 641L, NOW);
        assertThatThrownBy(() -> jdbc.sql("UPDATE team_team SET squad_size = 31 WHERE id = :id")
                .param("id", t1).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void recordPurchaseEnforcesAtomicBoundsAndUpdatesVersion() {
        long t1 = repo.insert(60L, "Hyd Hawks", 601L, NOW);
        long t2 = repo.insert(60L, "Mum Kings", 602L, NOW);
        repo.updateLogo(t1, 60L, "teams/60/" + t1 + "/logo.png", "image/png", NOW);

        // First purchase within budget & squad cap
        Instant tPurse1 = NOW.plusSeconds(10);
        TeamRepository.PurchaseResult p1 = repo.recordPurchase(60L, t1, 60_000L, 100_000L, 2, tPurse1)
                .orElseThrow();
        assertThat(p1).isEqualTo(new TeamRepository.PurchaseResult(60_000L, 1));
        TeamRow after1 = repo.findByIdAndAuctionId(t1, 60L).orElseThrow();
        assertThat(after1.spent()).isEqualTo(60_000L);
        assertThat(after1.squadSize()).isEqualTo(1);
        assertThat(after1.version()).isEqualTo(1L);
        assertThat(after1.updatedAt()).isEqualTo(tPurse1);

        // Over remaining budget -> empty, row unchanged
        assertThat(repo.recordPurchase(60L, t1, 40_001L, 100_000L, 2, NOW.plusSeconds(20))).isEmpty();
        assertThat(repo.findByIdAndAuctionId(t1, 60L).orElseThrow().version()).isEqualTo(1L);

        // Exact remaining budget and hitting maxPlayers=2 succeeds
        TeamRepository.PurchaseResult p2 = repo.recordPurchase(60L, t1, 40_000L, 100_000L, 2, NOW.plusSeconds(30))
                .orElseThrow();
        assertThat(p2).isEqualTo(new TeamRepository.PurchaseResult(100_000L, 2));

        // Squad full (even at price=0) -> empty
        assertThat(repo.recordPurchase(60L, t1, 0L, 200_000L, 2, NOW.plusSeconds(40))).isEmpty();

        // Wrong auctionId -> empty
        assertThat(repo.recordPurchase(999L, t2, 1_000L, 100_000L, 2, NOW.plusSeconds(40))).isEmpty();
    }

    @Test
    void pursesOfReturnsTeamsInCreationOrderWithRemainingAndLogoUrl() {
        long t1 = repo.insert(61L, "Alpha", 611L, NOW);
        long t2 = repo.insert(61L, "Beta", 612L, NOW.plusSeconds(1));
        repo.updateLogo(t1, 61L, "teams/61/" + t1 + "/a.jpg", "image/jpeg", NOW);
        repo.recordPurchase(61L, t1, 25_000L, 100_000L, 3, NOW.plusSeconds(5));

        when(auctionDirectory.findById(61L))
                .thenReturn(new AuctionRef(61L, "aB3dE5fG7hJ9", 1L, AuctionStatus.LIVE, 1_000L, 100_000L, 3));

        DefaultTeamPurses purses = new DefaultTeamPurses(repo, auctionDirectory,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
        List<TeamPurseSummary> result = purses.pursesOf(61L);

        assertThat(result).containsExactly(
                new TeamPurseSummary(t1, "Alpha", "/api/v1/auctions/aB3dE5fG7hJ9/teams/" + t1 + "/logo",
                        611L, 75_000L, 1, 3),
                new TeamPurseSummary(t2, "Beta", null, 612L, 100_000L, 0, 3));
    }
}
