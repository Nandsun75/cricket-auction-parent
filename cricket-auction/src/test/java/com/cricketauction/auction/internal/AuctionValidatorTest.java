package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.common.validation.RoundAmount;
import com.cricketauction.common.web.ApiException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuctionValidatorTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Test
    void acceptsValidCreateAndTrimsNameAndSortsSlabs() {
        AuctionRequest request = new AuctionRequest(
                "  City Premier League 2027  ",
                "2027-01-20T19:00:00+05:30",
                100_000,
                11,
                15,
                1_000,
                500,
                List.of(slab(50_000, 5_000), slab(10_000, 1_000)));

        AuctionValidator.ValidAuction valid = AuctionValidator.validateCreate(request);

        assertThat(valid.name()).isEqualTo("City Premier League 2027");
        assertThat(valid.scheduledStartAt()).isEqualTo(Instant.parse("2027-01-20T13:30:00Z"));
        assertThat(valid.bidSlabs()).containsExactly(
                new BidSlab(10_000L, 1_000L),
                new BidSlab(50_000L, 5_000L));
    }

    @Test
    void emptyCreateNamesExactlySevenRequiredFields() {
        AuctionRequest empty = new AuctionRequest(null, null, null, null, null, null, null, null);

        ApiException ex = catchApi(() -> AuctionValidator.validateCreate(empty));
        assertThat(ex.errorCode()).isEqualTo("VALIDATION_FAILED");
        assertThat(errorFields(ex)).containsExactlyInAnyOrder(
                "name", "scheduledStartAt", "budgetPerTeam",
                "minPlayersPerTeam", "maxPlayersPerTeam", "minBid", "bidIncrement");
    }

    @Test
    void rejectsWrongJsonTypesAndOverflowWithoutCoercion() {
        AuctionRequest bad = new AuctionRequest(
                123,
                1766237400,
                "100000",
                11.5,
                BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE),
                "1000",
                500.0,
                null);

        ApiException ex = catchApi(() -> AuctionValidator.validateCreate(bad));
        assertThat(ex.errorCode()).isEqualTo("VALIDATION_FAILED");
        assertThat(errorFields(ex)).containsExactlyInAnyOrder(
                "name", "scheduledStartAt", "budgetPerTeam",
                "minPlayersPerTeam", "maxPlayersPerTeam", "minBid", "bidIncrement");
    }

    @Test
    void validatesStartTimeRangePastAndTooFar() {
        ApiException past = catchApi(() -> AuctionValidator.validateStartTimeRange(NOW.minusSeconds(1), NOW));
        assertThat(past.errorCode()).isEqualTo("START_TIME_NOT_IN_FUTURE");
        assertThat(errorFields(past)).containsExactly("scheduledStartAt");

        ApiException equal = catchApi(() -> AuctionValidator.validateStartTimeRange(NOW, NOW));
        assertThat(equal.errorCode()).isEqualTo("START_TIME_NOT_IN_FUTURE");

        // Exactly 365 days is allowed; 365 days + 1 second is rejected
        AuctionValidator.validateStartTimeRange(NOW.plusSeconds(365L * 86400L), NOW);

        ApiException tooFar = catchApi(() -> AuctionValidator.validateStartTimeRange(
                NOW.plusSeconds(365L * 86400L + 1L), NOW));
        assertThat(tooFar.errorCode()).isEqualTo("START_TIME_TOO_FAR");
        assertThat(errorFields(tooFar)).containsExactly("scheduledStartAt");
    }

    @Test
    void rejectsNonRoundMinBidWithContractMessage() {
        AuctionRequest req = validRequest(100_000, 11, 15, 2_500, 500, null);
        ApiException ex = catchApi(() -> AuctionValidator.validateCreate(req));
        assertThat(errorFields(ex)).containsExactly("minBid");
        assertThat(fieldErrors(ex).getFirst().get("message")).isEqualTo(RoundAmount.MESSAGE);
    }

    @Test
    void validatesCrossFieldRulesAndSkipsWhenComponentInvalid() {
        // 15 * 7,000 = 105,000 > 100,000 -> budgetPerTeam
        ApiException minSquad = catchApi(() -> AuctionValidator.validateCreate(
                validRequest(100_000, 15, 15, 7_000, 500, null)));
        assertThat(errorFields(minSquad)).containsExactly("budgetPerTeam");

        // 7% cap at budget 1,000: 70 ok, 80 rejected
        AuctionValidator.validateCreate(validRequest(1_000, 1, 1, 70, 10, null));
        ApiException overCap = catchApi(() -> AuctionValidator.validateCreate(
                validRequest(1_000, 1, 1, 80, 10, null)));
        assertThat(errorFields(overCap)).containsExactly("minBid");
    }

    @Test
    void unsortedSlabsReportAsSentZeroBasedIndexes() {
        // AC-16a duplicate: [ {50000, 5000}, {10000, 1000}, {10000, 2000} ] -> bidSlabs[2].fromAmount
        ApiException dup = catchApi(() -> AuctionValidator.validateCreate(validRequest(
                100_000, 11, 15, 1_000, 500,
                List.of(slab(50_000, 5_000), slab(10_000, 1_000), slab(10_000, 2_000)))));
        assertThat(errorFields(dup)).containsExactly("bidSlabs[2].fromAmount");

        // AC-16a non-growing: [ {50000, 1000}, {10000, 2000} ] -> bidSlabs[0].increment
        ApiException growth = catchApi(() -> AuctionValidator.validateCreate(validRequest(
                100_000, 11, 15, 1_000, 500,
                List.of(slab(50_000, 1_000), slab(10_000, 2_000)))));
        assertThat(errorFields(growth)).containsExactly("bidSlabs[0].increment");
    }

    @Test
    void enforcesSlabCountNonArrayNonObjectAndRangeRules() {
        // 11 slabs -> bidSlabs
        List<Map<String, Object>> eleven = new ArrayList<>();
        for (int i = 2; i <= 9; i++) {
            eleven.add(slab(i * 1_000, (i + 4) * 100));
        }
        eleven.add(slab(10_000, 2_000));
        eleven.add(slab(20_000, 3_000));
        eleven.add(slab(30_000, 4_000));
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateCreate(
                validRequest(100_000, 11, 15, 1_000, 500, eleven))))).containsExactly("bidSlabs");

        // non-array -> bidSlabs
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateCreate(
                validRequest(100_000, 11, 15, 1_000, 500, Map.of()))))).containsExactly("bidSlabs");

        // non-object element -> bidSlabs[0]
        List<Object> withNull = new ArrayList<>();
        withNull.add(null);
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateCreate(
                validRequest(100_000, 11, 15, 1_000, 500, withNull))))).containsExactly("bidSlabs[0]");

        // fromAmount == minBid and fromAmount == budget
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateCreate(
                validRequest(100_000, 11, 15, 1_000, 500, List.of(slab(1_000, 1_000)))))))
                .containsExactly("bidSlabs[0].fromAmount");
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateCreate(
                validRequest(100_000, 11, 15, 1_000, 500, List.of(slab(100_000, 1_000)))))))
                .containsExactly("bidSlabs[0].fromAmount");

        // increment == budget is allowed (AC-15)
        AuctionValidator.validateCreate(validRequest(100_000, 11, 15, 1_000, 500, List.of(slab(90_000, 100_000))));
    }

    @Test
    void updateRequiresNonNegativeIntegerVersion() {
        UpdateAuctionRequest missingVersion = new UpdateAuctionRequest(
                "League", "2027-01-20T13:30:00Z", 100_000, 11, 15, 1_000, 500, null, null);
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateUpdate(missingVersion))))
                .containsExactly("version");

        UpdateAuctionRequest negativeVersion = new UpdateAuctionRequest(
                "League", "2027-01-20T13:30:00Z", 100_000, 11, 15, 1_000, 500, null, -1);
        assertThat(errorFields(catchApi(() -> AuctionValidator.validateUpdate(negativeVersion))))
                .containsExactly("version");
    }

    @Test
    void validatesListQueryParametersStrictly() {
        AuctionValidator.ListQuery defaults = AuctionValidator.validateListQuery(null, null, null, null);
        assertThat(defaults.statuses()).isEmpty();
        assertThat(defaults.roles()).isEmpty();
        assertThat(defaults.page()).isEqualTo(0);
        assertThat(defaults.size()).isEqualTo(20);

        AuctionValidator.ListQuery valid = AuctionValidator.validateListQuery(
                new String[]{"DRAFT", "LIVE"}, new String[]{"AUCTIONEER", "PLAYER"}, "2", "100");
        assertThat(valid.statuses()).containsExactlyInAnyOrder(AuctionStatus.DRAFT, AuctionStatus.LIVE);
        assertThat(valid.roles()).containsExactlyInAnyOrder(ParticipationRole.AUCTIONEER, ParticipationRole.PLAYER);
        assertThat(valid.page()).isEqualTo(2);
        assertThat(valid.size()).isEqualTo(100);

        // Empty ?role= and lowercase ?status=draft and bad paging
        ApiException bad = catchApi(() -> AuctionValidator.validateListQuery(
                new String[]{"draft"}, new String[]{""}, "-1", "101"));
        assertThat(errorFields(bad)).containsExactlyInAnyOrder("status", "role", "page", "size");
    }

    private static AuctionRequest validRequest(Object budget, Object min, Object max, Object minBid,
                                               Object inc, Object slabs) {
        return new AuctionRequest("City Premier League", "2027-01-20T13:30:00Z", budget, min, max, minBid, inc, slabs);
    }

    private static Map<String, Object> slab(Object fromAmount, Object increment) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("fromAmount", fromAmount);
        map.put("increment", increment);
        return map;
    }

    private static ApiException catchApi(Runnable action) {
        final ApiException[] holder = new ApiException[1];
        assertThatThrownBy(action::run)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> holder[0] = (ApiException) e);
        return holder[0];
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> fieldErrors(ApiException ex) {
        return (List<Map<String, String>>) ex.properties().get("fieldErrors");
    }

    private static List<String> errorFields(ApiException ex) {
        return fieldErrors(ex).stream().map(m -> m.get("field")).toList();
    }
}
