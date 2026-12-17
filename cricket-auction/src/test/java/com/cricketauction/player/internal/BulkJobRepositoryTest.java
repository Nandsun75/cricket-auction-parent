package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.internal.BulkJobRepository.JobRow;
import com.cricketauction.player.internal.BulkJobRepository.Status;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.context.ActiveProfiles;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, BulkJobRepository.class, PlayerRepository.class})
@ActiveProfiles("test")
class BulkJobRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Autowired
    BulkJobRepository repo;

    @Autowired
    PlayerRepository players;

    @Test
    void insertsARunningJobAndAddsBatchesUntilItFinishes() {
        long id = repo.insertRunning(2001L, "players.xlsx", 5, 1,
                "[{\"row\":3,\"field\":\"role\",\"message\":\"x\"}]", NOW);

        JobRow started = repo.findById(id).orElseThrow();
        assertThat(started.status()).isEqualTo(Status.RUNNING);
        assertThat(started.fileName()).isEqualTo("players.xlsx");
        assertThat(started.totalRows()).isEqualTo(5);
        assertThat(started.importedRows()).isZero();
        assertThat(started.failedRows()).isEqualTo(1);
        assertThat(started.heartbeatAt()).isEqualTo(NOW);
        assertThat(started.finishedAt()).isNull();

        assertThat(repo.recordBatch(id, 3, 1,
                "[{\"row\":6,\"field\":\"phone\",\"message\":\"y\"}]", NOW.plusSeconds(5))).isEqualTo(1);
        assertThat(repo.finish(id, Status.COMPLETED, NOW.plusSeconds(6))).isEqualTo(1);

        JobRow done = repo.findById(id).orElseThrow();
        assertThat(done.status()).isEqualTo(Status.COMPLETED);
        assertThat(done.importedRows()).isEqualTo(3);
        assertThat(done.failedRows()).isEqualTo(2);
        assertThat(done.errorsJson()).contains("\"row\": 3").contains("\"row\": 6");
        assertThat(done.finishedAt()).isEqualTo(NOW.plusSeconds(6));

        // A finished job takes no more batches and cannot finish twice
        assertThat(repo.recordBatch(id, 1, 0, "[]", NOW.plusSeconds(7))).isZero();
        assertThat(repo.finish(id, Status.FAILED, NOW.plusSeconds(7))).isZero();
        assertThat(repo.findById(id + 1000)).isEmpty();
    }

    @Test
    void allowsOneRunningJobPerAuction() {
        long first = repo.insertRunning(2002L, null, 1, 0, "[]", NOW);
        repo.insertRunning(2003L, null, 1, 0, "[]", NOW);
        repo.finish(first, Status.COMPLETED, NOW);
        repo.insertRunning(2002L, null, 1, 0, "[]", NOW);

        // Last statement: a failed statement ends the test transaction in Postgres
        assertThatThrownBy(() -> repo.insertRunning(2002L, null, 1, 0, "[]", NOW))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {"0,NULL", "1001,NULL", "1,''"})
    void refusesRowsTheTableDoesNotAllow(int totalRows, String fileName) {
        assertThatThrownBy(() -> repo.insertRunning(2004L, fileName, totalRows, 0, "[]", NOW))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void treatsAJobWithAnOldHeartbeatAsStoppedAndFailsIt() {
        long stale = repo.insertRunning(2005L, null, 1, 0, "[]", NOW.minusSeconds(300));
        long fresh = repo.insertRunning(2006L, null, 1, 0, "[]", NOW.minusSeconds(30));
        long otherStale = repo.insertRunning(2007L, null, 1, 0, "[]", NOW.minusSeconds(300));
        Instant staleBefore = NOW.minusSeconds(120);

        assertThat(repo.hasLiveRunning(2005L, staleBefore)).isFalse();
        assertThat(repo.hasLiveRunning(2006L, staleBefore)).isTrue();
        assertThat(repo.hasLiveRunning(2099L, staleBefore)).isFalse();

        // One auction only
        assertThat(repo.failStale(2005L, staleBefore, NOW)).isEqualTo(1);
        assertThat(repo.findById(stale).orElseThrow().status()).isEqualTo(Status.FAILED);
        assertThat(repo.findById(otherStale).orElseThrow().status()).isEqualTo(Status.RUNNING);

        // Every auction (startup)
        assertThat(repo.failStale(null, staleBefore, NOW)).isGreaterThanOrEqualTo(1);
        assertThat(repo.findById(otherStale).orElseThrow().status()).isEqualTo(Status.FAILED);
        assertThat(repo.findById(otherStale).orElseThrow().finishedAt()).isEqualTo(NOW);
        assertThat(repo.findById(fresh).orElseThrow().status()).isEqualTo(Status.RUNNING);
    }

    @Test
    void deletesAnAuctionsJobs() {
        long gone = repo.insertRunning(2008L, null, 1, 0, "[]", NOW);
        long kept = repo.insertRunning(2009L, null, 1, 0, "[]", NOW);

        repo.deleteAllByAuction(2008L);

        assertThat(repo.findById(gone)).isEmpty();
        assertThat(repo.findById(kept)).isPresent();
    }

    @Test
    void findsPhonesAlreadyUsedInTheAuction() {
        players.insert(2010L, new PlayerValidator.ValidPlayer(
                "A", null, PlayerRole.BATSMAN, "9000000001", null), null, NOW);
        players.insert(2011L, new PlayerValidator.ValidPlayer(
                "B", null, PlayerRole.BATSMAN, "9000000002", null), null, NOW);

        assertThat(repo.findUsedPhones(2010L, List.of("9000000001", "9000000002", "9000000003")))
                .containsExactly("9000000001");
        assertThat(repo.findUsedPhones(2010L, List.of())).isEmpty();
    }
}
