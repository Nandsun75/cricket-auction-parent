package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
    TestcontainersConfiguration.class,
    TeamRepository.class,
    DefaultTeamCountProvider.class,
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
    JdbcClient jdbc;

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

        // Delete by auction cleans only that auction
        assertThat(repo.deleteByAuctionId(10L)).isEqualTo(2);
        assertThat(repo.countByAuctionId(10L)).isZero();
        assertThat(repo.countByAuctionId(20L)).isEqualTo(1);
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
}
