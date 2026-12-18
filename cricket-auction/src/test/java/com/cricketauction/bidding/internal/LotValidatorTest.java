package com.cricketauction.bidding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

class LotValidatorTest {

    @Test
    void acceptsValidLotIdAndNonNegativeVersion() {
        LotValidator.ValidUnsold zero = LotValidator.validateUnsold(new UnsoldRequest("lot-1", 0));
        assertThat(zero.lotId()).isEqualTo("lot-1");
        assertThat(zero.version()).isZero();

        LotValidator.ValidUnsold large = LotValidator.validateUnsold(new UnsoldRequest("lot-2", 5L));
        assertThat(large.version()).isEqualTo(5L);

        LotValidator.ValidSold sold = LotValidator.validateSold(new SoldRequest("lot-3", 2));
        assertThat(sold.lotId()).isEqualTo("lot-3");
        assertThat(sold.version()).isEqualTo(2L);
    }

    @Test
    void acceptsZeroAndNegativeIntegersForBidAmountSoBusinessValidationHandlesThem() {
        LotValidator.ValidBid zero = LotValidator.validateBid(new BidRequest("lot-1", 0, 0));
        assertThat(zero.amount()).isZero();

        LotValidator.ValidBid negative = LotValidator.validateBid(new BidRequest("lot-1", 1, -500));
        assertThat(negative.amount()).isEqualTo(-500L);

        LotValidator.ValidBid positive = LotValidator.validateBid(new BidRequest("lot-1", 1, 1_500L));
        assertThat(positive.amount()).isEqualTo(1_500L);
    }

    static Stream<Object> invalidLotIds() {
        return Stream.of(null, "", "   ", 123, true, List.of("a"), Map.of("id", "a"));
    }

    @ParameterizedTest
    @MethodSource("invalidLotIds")
    void rejectsInvalidLotIdTypesAndBlankValues(Object badLotId) {
        assertThatThrownBy(() -> LotValidator.validateUnsold(new UnsoldRequest(badLotId, 0)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(api.properties().get("fieldErrors")).isEqualTo(
                            List.of(Map.of("field", "lotId", "message", "must be a non-blank string")));
                });
    }

    static Stream<Object> invalidVersions() {
        return Stream.of(null, -1, -1L, 1.5, 0.0, "0", true, BigInteger.TEN, List.of(0));
    }

    @ParameterizedTest
    @MethodSource("invalidVersions")
    void rejectsInvalidVersionTypesAndNegatives(Object badVersion) {
        assertThatThrownBy(() -> LotValidator.validateUnsold(new UnsoldRequest("lot-1", badVersion)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(api.properties().get("fieldErrors")).isEqualTo(
                            List.of(Map.of("field", "version",
                                    "message", "must be an integer greater than or equal to 0")));
                });
    }

    static Stream<Object> invalidAmounts() {
        return Stream.of(null, 1000.5, 0.0, "1000", true, BigInteger.TEN, List.of(1000));
    }

    @ParameterizedTest
    @MethodSource("invalidAmounts")
    void rejectsMissingOrNonIntegerBidAmounts(Object badAmount) {
        assertThatThrownBy(() -> LotValidator.validateBid(new BidRequest("lot-1", 0, badAmount)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(api.properties().get("fieldErrors")).isEqualTo(
                            List.of(Map.of("field", "amount", "message", "must be an integer")));
                });
    }

    @Test
    void collectsAllFieldErrorsTogether() {
        assertThatThrownBy(() -> LotValidator.validateBid(new BidRequest(" ", "0", "1000")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> errors = (List<Map<String, String>>) api.properties().get("fieldErrors");
                    assertThat(errors).hasSize(3);
                });
    }

    // ------------------------------------------------------------------ FEAT-024: optional put-up body

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String JSON_TYPE = "application/json";

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
        // no body or no JSON Content-Type -> random pick, body ignored (FEAT-007 behaviour)
        "application/json, NULL",
        "application/json, '   '",
        "NULL, '{\"playerId\":5}'",
        "text/plain, '{\"playerId\":5}'",
        "text/plain, 'arbitrary non-json body'",
        "not a media type, '{\"playerId\":5}'",
        // JSON without a playerId -> random pick
        "application/json, 'null'",
        "application/json, '{}'",
        "application/json, '{\"playerId\":null}'",
        "application/json, '{\"openingPrice\":999999,\"extra\":\"ignored\"}'"
    })
    void putUpWithoutAChoiceIsARandomPick(String contentType, String body) {
        assertThat(LotValidator.validatePutUp(JSON, contentType, body)).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "application/json, '{\"playerId\":41}', 41",
        "application/json;charset=UTF-8, '{\"playerId\":41,\"extra\":true}', 41",
        "application/problem+json, '{\"playerId\":41}', 41",
        "application/json, '{\"playerId\":\"41\"}', 41",
        "application/json, '{\"playerId\":9223372036854775807}', 9223372036854775807"
    })
    void putUpReadsTheChosenPlayerId(String contentType, String body, long expected) {
        assertThat(LotValidator.validatePutUp(JSON, contentType, body)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"playerId\":0}",
        "{\"playerId\":-3}",
        "{\"playerId\":92233720368547758070}",
        "{\"playerId\":\"0b6f2c1e-9d7a-4f1b-8f3e-2a1c5d6e7f80\"}",
        "{\"playerId\":\"\"}",
        "{\"playerId\":\"041\"}",
        "{\"playerId\":\"-41\"}"
    })
    void putUpTreatsUnknownIdsAsAPlayerThatDoesNotExist(String body) {
        assertThat(LotValidator.validatePutUp(JSON, JSON_TYPE, body)).isEqualTo(LotValidator.NO_SUCH_PLAYER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{bad", "[]", "\"str\"", "41", "{\"playerId\":41"})
    void putUpRejectsMalformedOrNonObjectJson(String body) {
        assertThatThrownBy(() -> LotValidator.validatePutUp(JSON, JSON_TYPE, body))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(api.properties()).doesNotContainKey("fieldErrors");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"playerId\":41.5}", "{\"playerId\":41.0}", "{\"playerId\":true}",
        "{\"playerId\":[41]}", "{\"playerId\":{\"id\":41}}"
    })
    void putUpRejectsAPlayerIdOfTheWrongJsonType(String body) {
        assertThatThrownBy(() -> LotValidator.validatePutUp(JSON, JSON_TYPE, body))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    assertThat(api.properties().get("fieldErrors")).isEqualTo(
                            List.of(Map.of("field", "playerId", "message", "must be an integer")));
                });
    }
}
