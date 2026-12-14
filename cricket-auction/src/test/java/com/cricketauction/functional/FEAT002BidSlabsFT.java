package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.ROUND_AMOUNT_MESSAGE;
import static com.cricketauction.functional.AuctionTestHelper.createAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.slab;
import static com.cricketauction.functional.AuctionTestHelper.slabCreateBody;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-002 AC-13..AC-17 (including AC-16a): optional bid slabs on create, read, and edit,
 * sorting, boundaries, round numbers, strict growth, as-sent 0-based error indices, and atomic edits.
 */
@Tag("FEAT-002")
class FEAT002BidSlabsFT extends FunctionalTestBase {

    // ------------------------------------------------------------------ AC-13 (valid slabs)

    @Test
    @Tag("AC-13")
    void validSlabsAreStoredAndReturnedSortedOnCreateAndGet() {
        String token = registerAuctioneer();
        Response created = postAuction(token, slabCreateBody());

        created.then()
                .statusCode(201)
                .body("bidSlabs.size()", equalTo(2))
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000));

        String id = created.path("id");
        // GET with owner token and public GET without token both return sorted slabs
        getAuction(token, id).then()
                .statusCode(200)
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000));
        getAuction(id).then()
                .statusCode(200)
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000));
    }

    @Test
    @Tag("AC-13")
    void slabsSentInReverseOrderAreReturnedSortedByFromAmount() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidSlabs", List.of(slab(50_000L, 5_000L), slab(10_000L, 1_000L)));

        Response created = postAuction(token, body);
        created.then()
                .statusCode(201)
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000));

        getAuction(created.path("id")).then()
                .statusCode(200)
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000));
    }

    @Test
    @Tag("AC-13")
    void emptyAndNullBidSlabsAreAcceptedAsEmptyList() {
        String token = registerAuctioneer();

        Map<String, Object> emptySlabs = validCreateBody();
        emptySlabs.put("bidSlabs", List.of());
        postAuction(token, emptySlabs).then().statusCode(201).body("bidSlabs", empty());

        Map<String, Object> nullSlabs = validCreateBody();
        nullSlabs.put("bidSlabs", null);
        postAuction(token, nullSlabs).then().statusCode(201).body("bidSlabs", empty());
    }

    @Test
    @Tag("AC-13")
    void tenValidSlabsAreAccepted() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidSlabs", List.of(
                slab(2_000L, 600L),
                slab(3_000L, 700L),
                slab(4_000L, 800L),
                slab(5_000L, 900L),
                slab(6_000L, 1_000L),
                slab(7_000L, 2_000L),
                slab(8_000L, 3_000L),
                slab(9_000L, 4_000L),
                slab(10_000L, 5_000L),
                slab(20_000L, 6_000L)));

        postAuction(token, body)
                .then()
                .statusCode(201)
                .body("bidSlabs.size()", equalTo(10))
                .body("bidSlabs[*].fromAmount", contains(
                        2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000, 9_000, 10_000, 20_000))
                .body("bidSlabs[*].increment", contains(
                        600, 700, 800, 900, 1_000, 2_000, 3_000, 4_000, 5_000, 6_000));
    }

    // ------------------------------------------------------------------ AC-14 (count, type, round)

    @Test
    @Tag("AC-14")
    void elevenSlabsAreRejectedAndCreateNothing() {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidSlabs", List.of(
                slab(2_000L, 600L),
                slab(3_000L, 700L),
                slab(4_000L, 800L),
                slab(5_000L, 900L),
                slab(6_000L, 1_000L),
                slab(7_000L, 2_000L),
                slab(8_000L, 3_000L),
                slab(9_000L, 4_000L),
                slab(10_000L, 5_000L),
                slab(20_000L, 6_000L),
                slab(30_000L, 7_000L)));

        postAuction(token, body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("requestId", notNullValue())
                .body("fieldErrors[*].field", hasItem("bidSlabs"));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-14")
    void nonArrayBidSlabsIsRejectedNamingBidSlabs() {
        String token = registerAuctioneer();

        Map<String, Object> objBody = validCreateBody();
        objBody.put("bidSlabs", Map.of("fromAmount", 10_000L, "increment", 1_000L));
        postAuction(token, objBody)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs"));

        Map<String, Object> numBody = validCreateBody();
        numBody.put("bidSlabs", 5);
        postAuction(token, numBody)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs"));

        Map<String, Object> strBody = validCreateBody();
        strBody.put("bidSlabs", "none");
        postAuction(token, strBody)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs"));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-14")
    @Tag("EDGE")
    void nonObjectOrNullSlabElementIsRejectedNamingTheElement() {
        String token = registerAuctioneer();

        Map<String, Object> numElem = validCreateBody();
        numElem.put("bidSlabs", List.of(123));
        postAuction(token, numElem)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0]"));

        Map<String, Object> nullElem = validCreateBody();
        List<Object> listWithNull = new ArrayList<>();
        listWithNull.add(null);
        nullElem.put("bidSlabs", listWithNull);
        postAuction(token, nullElem)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0]"));
    }

    @Test
    @Tag("AC-14")
    void nonRoundSlabFromAmountOrIncrementIsRejectedWithRoundMessage() {
        String token = registerAuctioneer();

        Map<String, Object> badFrom = validCreateBody();
        badFrom.put("bidSlabs", List.of(slab(15_000L, 1_000L)));
        postAuction(token, badFrom)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[?(@.field == 'bidSlabs[0].fromAmount')].message",
                        hasItem(containsString(ROUND_AMOUNT_MESSAGE)));

        Map<String, Object> badInc = validCreateBody();
        badInc.put("bidSlabs", List.of(slab(10_000L, 1_500L)));
        postAuction(token, badInc)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[?(@.field == 'bidSlabs[0].increment')].message",
                        hasItem(containsString(ROUND_AMOUNT_MESSAGE)));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    @Test
    @Tag("AC-14")
    void missingOrWrongTypedSlabFieldsAreRejectedNamingTheField() {
        String token = registerAuctioneer();

        Map<String, Object> missingInc = validCreateBody();
        missingInc.put("bidSlabs", List.of(Map.of("fromAmount", 10_000L)));
        postAuction(token, missingInc)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        Map<String, Object> missingFrom = validCreateBody();
        missingFrom.put("bidSlabs", List.of(Map.of("increment", 1_000L)));
        postAuction(token, missingFrom)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].fromAmount"));

        Map<String, Object> stringFrom = validCreateBody();
        stringFrom.put("bidSlabs", List.of(slab("10000", 1_000L)));
        postAuction(token, stringFrom)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].fromAmount"));

        Map<String, Object> decimalInc = validCreateBody();
        decimalInc.put("bidSlabs", List.of(slab(10_000L, 1_000.5)));
        postAuction(token, decimalInc)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        Map<String, Object> zeroFrom = validCreateBody();
        zeroFrom.put("bidSlabs", List.of(slab(0L, 1_000L)));
        postAuction(token, zeroFrom)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].fromAmount"));

        Map<String, Object> zeroInc = validCreateBody();
        zeroInc.put("bidSlabs", List.of(slab(10_000L, 0L)));
        postAuction(token, zeroInc)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        listAuctions(token).then().statusCode(200).body("items", empty());
    }

    // ------------------------------------------------------------------ AC-15 (range)

    @ParameterizedTest
    @Tag("AC-15")
    @ValueSource(longs = {1_000L, 500L, 100_000L, 200_000L})
    void slabFromAmountAtOrOutsideMinBidAndBudgetIsRejected(long badFrom) {
        String token = registerAuctioneer();
        Map<String, Object> body = validCreateBody();
        body.put("bidSlabs", List.of(slab(badFrom, 1_000L)));

        postAuction(token, body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].fromAmount"));
    }

    @Test
    @Tag("AC-15")
    void slabIncrementAboveBudgetIsRejectedAndEqualToBudgetIsAccepted() {
        String token = registerAuctioneer();

        Map<String, Object> tooHigh = validCreateBody();
        tooHigh.put("bidSlabs", List.of(slab(90_000L, 200_000L)));
        postAuction(token, tooHigh)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        Map<String, Object> equalToBudget = validCreateBody();
        equalToBudget.put("bidSlabs", List.of(slab(90_000L, 100_000L)));
        postAuction(token, equalToBudget)
                .then()
                .statusCode(201)
                .body("bidSlabs[*].fromAmount", contains(90_000))
                .body("bidSlabs[*].increment", contains(100_000));
    }

    // ------------------------------------------------------------------ AC-16 (growth & uniqueness)

    @Test
    @Tag("AC-16")
    void duplicateFromAmountAndNonGrowingIncrementsAreRejected() {
        String token = registerAuctioneer();

        Map<String, Object> duplicateFrom = validCreateBody();
        duplicateFrom.put("bidSlabs", List.of(slab(10_000L, 1_000L), slab(10_000L, 2_000L)));
        postAuction(token, duplicateFrom)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[1].fromAmount"));

        Map<String, Object> equalIncrement = validCreateBody();
        equalIncrement.put("bidSlabs", List.of(slab(10_000L, 5_000L), slab(50_000L, 5_000L)));
        postAuction(token, equalIncrement)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[1].increment"));

        Map<String, Object> shrinkingIncrement = validCreateBody();
        shrinkingIncrement.put("bidSlabs", List.of(slab(10_000L, 5_000L), slab(50_000L, 1_000L)));
        postAuction(token, shrinkingIncrement)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[1].increment"));

        Map<String, Object> equalDefault = validCreateBody();
        equalDefault.put("bidSlabs", List.of(slab(10_000L, 500L)));
        postAuction(token, equalDefault)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        Map<String, Object> belowDefault = validCreateBody();
        belowDefault.put("bidSlabs", List.of(slab(10_000L, 200L)));
        postAuction(token, belowDefault)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        Map<String, Object> validSingle = validCreateBody();
        validSingle.put("bidSlabs", List.of(slab(10_000L, 1_000L)));
        postAuction(token, validSingle).then().statusCode(201);
    }

    // ------------------------------------------------------------------ AC-16a (as-sent 0-based index, D-12)

    @Test
    @Tag("AC-16a")
    void unsortedSlabsReportErrorsUsingTheirAsSentZeroBasedIndex() {
        String token = registerAuctioneer();

        // Duplicate 10,000 appears second at index 2 as sent
        Map<String, Object> dupUnsorted = validCreateBody();
        dupUnsorted.put("bidSlabs", List.of(
                slab(50_000L, 5_000L),
                slab(10_000L, 1_000L),
                slab(10_000L, 2_000L)));
        postAuction(token, dupUnsorted)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[2].fromAmount"));

        // In sorted order 10,000->2,000 comes before 50,000->1,000; offender 50,000 was sent at index 0
        Map<String, Object> nonGrowingUnsorted = validCreateBody();
        nonGrowingUnsorted.put("bidSlabs", List.of(
                slab(50_000L, 1_000L),
                slab(10_000L, 2_000L)));
        postAuction(token, nonGrowingUnsorted)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        // First slab in sorted order (10,000) is not larger than default bidIncrement (500); sent at index 1
        Map<String, Object> firstNotAboveDefaultUnsorted = validCreateBody();
        firstNotAboveDefaultUnsorted.put("bidSlabs", List.of(
                slab(50_000L, 5_000L),
                slab(10_000L, 500L)));
        postAuction(token, firstNotAboveDefaultUnsorted)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[1].increment"));
    }

    // ------------------------------------------------------------------ AC-17 (edits and slabs)

    @Test
    @Tag("AC-17")
    void editReplacesClearsAndRevalidatesSlabsAtomically() {
        String token = registerAuctioneer();
        Map<String, Object> initial = slabCreateBody();
        Response created = createAuction(token, initial);
        String id = created.path("id");
        int v = created.path("version");

        // Replace with one slab
        Map<String, Object> replaceOne = editBody(validCreateBody(), v);
        replaceOne.put("scheduledStartAt", initial.get("scheduledStartAt"));
        replaceOne.put("bidSlabs", List.of(slab(20_000L, 2_000L)));
        putAuction(token, id, replaceOne)
                .then()
                .statusCode(200)
                .body("version", equalTo(v + 1))
                .body("bidSlabs.size()", equalTo(1))
                .body("bidSlabs[*].fromAmount", contains(20_000))
                .body("bidSlabs[*].increment", contains(2_000));

        // Omitting bidSlabs clears all stored slabs
        Map<String, Object> omitSlabs = editBody(validCreateBody(), v + 1);
        omitSlabs.put("scheduledStartAt", initial.get("scheduledStartAt"));
        putAuction(token, id, omitSlabs)
                .then()
                .statusCode(200)
                .body("version", equalTo(v + 2))
                .body("bidSlabs", empty());

        // Restore the two-slab body
        Map<String, Object> restoreSlabs = editBody(initial, v + 2);
        putAuction(token, id, restoreSlabs)
                .then()
                .statusCode(200)
                .body("version", equalTo(v + 3))
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000));

        // Raise minBid to 10,000 (with budget 200,000 so minBid itself is valid under 7% and min*minBid)
        // -> stored slab fromAmount 10,000 is no longer > minBid
        Map<String, Object> raiseMinBid = editBody(initial, v + 3);
        raiseMinBid.put("budgetPerTeam", 200_000L);
        raiseMinBid.put("minBid", 10_000L);
        putAuction(token, id, raiseMinBid)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].fromAmount"));

        // Nothing changed
        getAuction(token, id)
                .then()
                .statusCode(200)
                .body("minBid", equalTo(1_000))
                .body("budgetPerTeam", equalTo(100_000))
                .body("version", equalTo(v + 3))
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000))
                .body("bidSlabs[*].increment", contains(1_000, 5_000));

        // Raise bidIncrement to 1,000 -> first slab increment 1,000 is no longer > bidIncrement
        Map<String, Object> raiseIncrement = editBody(initial, v + 3);
        raiseIncrement.put("bidIncrement", 1_000L);
        putAuction(token, id, raiseIncrement)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[0].increment"));

        // Lower budgetPerTeam to 50,000 -> second slab fromAmount 50,000 is no longer < budgetPerTeam
        Map<String, Object> lowerBudget = editBody(initial, v + 3);
        lowerBudget.put("budgetPerTeam", 50_000L);
        putAuction(token, id, lowerBudget)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("bidSlabs[1].fromAmount"));

        // Still unchanged
        getAuction(token, id)
                .then()
                .statusCode(200)
                .body("bidIncrement", equalTo(500))
                .body("budgetPerTeam", equalTo(100_000))
                .body("version", equalTo(v + 3))
                .body("bidSlabs[*].fromAmount", contains(10_000, 50_000));

        // Explicit null clears slabs too
        Map<String, Object> nullSlabs = editBody(initial, v + 3);
        nullSlabs.put("bidSlabs", null);
        putAuction(token, id, nullSlabs)
                .then()
                .statusCode(200)
                .body("version", equalTo(v + 4))
                .body("bidSlabs", empty());
    }
}
