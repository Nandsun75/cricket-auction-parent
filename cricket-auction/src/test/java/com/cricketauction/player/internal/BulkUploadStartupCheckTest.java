package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BulkUploadStartupCheckTest {

    private static final BulkUploadProperties PACED = new BulkUploadProperties(100, Duration.ofMillis(500), null);
    private static final BulkUploadProperties DEFAULTS = new BulkUploadProperties(0, null, null);

    @Test
    void allowsPacingOnlyInLocalAndTestProfiles() {
        assertThatCode(() -> BulkUploadStartupCheck.check(Set.of("test"), PACED)).doesNotThrowAnyException();
        assertThatCode(() -> BulkUploadStartupCheck.check(Set.of("local", "test"), PACED))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> BulkUploadStartupCheck.check(Set.of("prod"), PACED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.player.bulk.batch-delay-ms");
        assertThatThrownBy(() -> BulkUploadStartupCheck.check(Set.of("test", "prod"), PACED))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> BulkUploadStartupCheck.check(Set.of("default"), PACED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void defaultsNeedNoProfileAndFixBadValues() {
        assertThatCode(() -> BulkUploadStartupCheck.check(Set.of("prod"), DEFAULTS)).doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThat(DEFAULTS.batchSize()).isEqualTo(100);
        org.assertj.core.api.Assertions.assertThat(DEFAULTS.batchDelayMs()).isZero();
        org.assertj.core.api.Assertions.assertThat(DEFAULTS.staleAfter()).isEqualTo(Duration.ofMinutes(2));
    }
}
