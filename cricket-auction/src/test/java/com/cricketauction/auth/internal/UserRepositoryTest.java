package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import com.cricketauction.auth.UserSummary;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, UserRepository.class})
class UserRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-14T06:00:00Z");

    @Autowired
    UserRepository repo;

    @Test
    void findsRegisteredUsersByPhoneIdAndBatchIdsWithMaskedPhone() {
        var ravi = repo.insertIfAbsent("+919876500101", "Ravi", "Kumar", NOW).orElseThrow();
        var suresh = repo.insertIfAbsent("+919876500102", "Suresh", null, NOW).orElseThrow();

        assertThat(repo.findByPhone("+919876500101"))
                .contains(new UserSummary(ravi.id(), "Ravi", "Kumar", "98******01"));
        assertThat(repo.findByPhone("+919876500102"))
                .contains(new UserSummary(suresh.id(), "Suresh", null, "98******02"));
        assertThat(repo.findByPhone("+919876500199")).isEmpty();

        assertThat(repo.findById(ravi.id()))
                .contains(new UserSummary(ravi.id(), "Ravi", "Kumar", "98******01"));
        assertThat(repo.findById(999_999L)).isEmpty();

        assertThat(repo.findByIds(Arrays.asList(ravi.id(), suresh.id(), ravi.id(), 999_999L, null)))
                .containsExactlyInAnyOrder(
                        new UserSummary(ravi.id(), "Ravi", "Kumar", "98******01"),
                        new UserSummary(suresh.id(), "Suresh", null, "98******02"));
        assertThat(repo.findByIds(List.of())).isEmpty();
        assertThat(repo.findByIds(null)).isEmpty();
    }
}
