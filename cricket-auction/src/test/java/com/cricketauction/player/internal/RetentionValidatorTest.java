package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.Captaincy;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FEAT-027 BR-3: retention body rules (strict JSON types, round price, captaincy CAPTAIN, VICE_CAPTAIN or null). */
class RetentionValidatorTest {

    @Test
    void acceptsNumericOrStringPlayerIdAndRoundPrice() {
        assertThat(RetentionValidator.validateRetain(new RetainPlayerRequest("17", 20_000, null)))
                .isEqualTo(new RetentionValidator.ValidRetain(17L, 20_000L));
        assertThat(RetentionValidator.validateRetain(new RetainPlayerRequest(17, 1_000_000_000L, null)))
                .isEqualTo(new RetentionValidator.ValidRetain(17L, 1_000_000_000L));
        assertThat(RetentionValidator.validateChange(new ChangeRetainedRequest(30_000, null)))
                .isEqualTo(new RetentionValidator.ValidChange(30_000L));
    }

    @Test
    void rejectsEveryBadFieldTogetherWith400ValidationFailed() {
        assertThatThrownBy(() -> RetentionValidator.validateRetain(new RetainPlayerRequest("0", 25_000, "BOSS")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(400);
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactly("playerId", "price", "captaincy");
                });
    }

    @Test
    void captaincyIsCaptainViceCaptainOrNullAndNothingElse() {
        assertThat(RetentionValidator.validateRetain(new RetainPlayerRequest(17, 20_000, "CAPTAIN")).captaincy())
                .isEqualTo(Captaincy.CAPTAIN);
        assertThat(RetentionValidator.validateChange(new ChangeRetainedRequest(20_000, "VICE_CAPTAIN")).captaincy())
                .isEqualTo(Captaincy.VICE_CAPTAIN);
        assertThat(RetentionValidator.validateChange(new ChangeRetainedRequest(20_000, null)).captaincy()).isNull();
        assertThat(RetentionValidator.validateRetain(new RetainPlayerRequest(17, 20_000, "RETAINED")).captaincy())
                .as("RETAINED is an alias of null (FEAT-036 BR-9)").isNull();
        assertThat(RetentionValidator.validateChange(new ChangeRetainedRequest(20_000, "RETAINED")).captaincy())
                .isNull();
        for (Object bad : List.of("captain", "retained", "BOSS", "", 1, true)) {
            assertThatThrownBy(() -> RetentionValidator.validateChange(new ChangeRetainedRequest(20_000, bad)))
                    .as("captaincy %s", bad)
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("captaincy"));
        }
    }

    @Test
    void aMissingCaptaincyKeyIsNotTheSameAsAnExplicitNull() {
        assertThat(RetentionValidator.validateChange(ChangeRetainedRequest.from(Map.of("price", 20_000)))
                .captaincyPresent()).isFalse();
        Map<String, Object> explicitNull = new java.util.HashMap<>();
        explicitNull.put("price", 20_000);
        explicitNull.put("captaincy", null);
        assertThat(RetentionValidator.validateChange(ChangeRetainedRequest.from(explicitNull)).captaincyPresent())
                .isTrue();
    }

    @Test
    void priceMustBeAJsonIntegerFrom1To1BillionAndRound() {
        for (Object bad : List.of("20000", 20_000.5, 0, -1_000, 2_000_000_000L, 1_500, 12_000,
                new BigInteger("99999999999999999999"), true)) {
            assertThatThrownBy(() -> RetentionValidator.validateChange(new ChangeRetainedRequest(bad, null)))
                    .as("price %s", bad)
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("price"));
        }
        assertThatThrownBy(() -> RetentionValidator.validateChange(new ChangeRetainedRequest(null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("price"));
    }

    @Test
    void playerIdMustBeAPositiveWholeNumber() {
        for (Object bad : List.of("abc", "-1", "01", "", 0, -5, 1.5, true)) {
            assertThatThrownBy(() -> RetentionValidator.validateRetain(new RetainPlayerRequest(bad, 2_000, null)))
                    .as("playerId %s", bad)
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(fields(e)).containsExactly("playerId"));
        }
    }

    @Test
    void priceBelowMinBidIs400OnPrice() {
        RetentionValidator.validateAtLeastMinBid(1_000L, 1_000L);
        assertThatThrownBy(() -> RetentionValidator.validateAtLeastMinBid(500L, 1_000L))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(400);
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(fields(e)).containsExactly("price");
                });
    }

    @SuppressWarnings("unchecked")
    private static List<String> fields(ApiException e) {
        List<Map<String, String>> errors = (List<Map<String, String>>) e.properties().get("fieldErrors");
        return errors.stream().map(m -> m.get("field")).toList();
    }
}
