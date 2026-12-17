package com.cricketauction.common.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RoundAmountTest {

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 5, 9, 10, 20, 70, 500, 1_000, 2_000, 3_000, 10_000, 1_000_000, 1_000_000_000})
    void acceptsRoundAmounts(long value) {
        assertThat(RoundAmount.isRound(value)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {-1_000, -1, 0, 11, 15, 250, 1_500, 1_600, 2_500, 7_001, 10_001, 123_456, 1_000_000_001, Long.MAX_VALUE})
    void rejectsNonRoundAndNonPositiveAmounts(long value) {
        assertThat(RoundAmount.isRound(value)).isFalse();
    }
}
