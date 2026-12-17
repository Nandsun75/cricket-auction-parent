package com.cricketauction.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class BusinessMetricsTest {

    @Test
    void outcomeIsTheLowerCaseErrorCode() {
        assertThat(BusinessMetrics.outcome("OTP_RATE_LIMITED")).isEqualTo("otp_rate_limited");
        assertThat(BusinessMetrics.outcome(null)).isEqualTo("error");
        assertThat(BusinessMetrics.outcome(" ")).isEqualTo("error");
    }

    @Test
    void recordsAtOnceWithoutATransaction() {
        List<String> recorded = new ArrayList<>();
        BusinessMetrics.afterCommit(() -> recorded.add("now"));
        assertThat(recorded).containsExactly("now");
    }

    @Test
    void recordsOnlyAfterTheTransactionCommits() {
        List<String> recorded = new ArrayList<>();
        TransactionSynchronizationManager.initSynchronization();
        try {
            BusinessMetrics.afterCommit(() -> recorded.add("committed"));
            assertThat(recorded).isEmpty();

            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            assertThat(recorded).containsExactly("committed");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
