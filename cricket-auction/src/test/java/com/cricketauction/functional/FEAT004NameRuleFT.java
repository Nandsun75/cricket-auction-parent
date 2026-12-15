package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.registerAuctioneer;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.PlayerTestHelper.editPlayerBody;
import static com.cricketauction.functional.PlayerTestHelper.getPlayer;
import static com.cricketauction.functional.PlayerTestHelper.listPlayers;
import static com.cricketauction.functional.PlayerTestHelper.postPlayer;
import static com.cricketauction.functional.PlayerTestHelper.putPlayer;
import static com.cricketauction.functional.PlayerTestHelper.validPlayerWithoutPhone;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-004 BR-4 and AC-23 (user, 2026-12-15): single add and edit refuse a firstName or lastName that
 * is TRUE/FALSE in any case or made only of digits ("must be a name, not TRUE, FALSE, a number or an
 * error value"), or that starts with a digit ("must not start with a number"); names with a letter
 * first are accepted.
 */
@Tag("FEAT-004")
class FEAT004NameRuleFT extends FunctionalTestBase {

    static final String NOT_A_NAME_MESSAGE = "must be a name, not TRUE, FALSE, a number or an error value";
    static final String STARTS_WITH_NUMBER_MESSAGE = "must not start with a number";

    private static void assertRefused(Response response, String field, String message) {
        response.then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem(field))
                .body("fieldErrors[?(@.field == '" + field + "')].message", everyItem(equalTo(message)))
                .body("fieldErrors[?(@.field == '" + field + "')].message", hasSize(1));
    }

    private static Map<String, Object> body(String firstName, String lastName) {
        return validPlayerWithoutPhone(firstName, lastName, "BATSMAN", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRUE", "false", "12345", "007", "1,000"})
    @Tag("AC-23")
    void addRefusesAFirstNameThatIsNotAName(String firstName) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        assertRefused(postPlayer(token, auctionId, body(firstName, null)), "firstName", NOT_A_NAME_MESSAGE);
        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"True", "18"})
    @Tag("AC-23")
    void addRefusesALastNameThatIsNotAName(String lastName) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        assertRefused(postPlayer(token, auctionId, body("Virat", lastName)), "lastName", NOT_A_NAME_MESSAGE);
        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rohit2", "Trueman"})
    @Tag("AC-23")
    void addAcceptsNamesWithALetterFirst(String firstName) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        postPlayer(token, auctionId, body(firstName, null))
                .then()
                .statusCode(201)
                .body("firstName", equalTo(firstName));
    }

    @Test
    @Tag("AC-23")
    void editToANameThatIsNotANameIsRefusedAndThePlayerIsUnchanged() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());
        long playerId = createPlayerId(token, auctionId, body("Rohit", "Sharma"));

        assertRefused(putPlayer(token, auctionId, playerId, editPlayerBody(body("FALSE", "Sharma"), 0)),
                "firstName", NOT_A_NAME_MESSAGE);

        getPlayer(token, auctionId, playerId)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Rohit"))
                .body("lastName", equalTo("Sharma"))
                .body("version", equalTo(0));
    }

    @Test
    @Tag("AC-23")
    void namesStartingWithANumberAreRefusedOnAddAndEdit() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        assertRefused(postPlayer(token, auctionId, body("2Pac", null)), "firstName", STARTS_WITH_NUMBER_MESSAGE);
        assertRefused(postPlayer(token, auctionId, body("Virat", "7Kohli")), "lastName", STARTS_WITH_NUMBER_MESSAGE);
        listPlayers(token, auctionId).then().statusCode(200).body("$", hasSize(0));

        long playerId = createPlayerId(token, auctionId, body("Rohit", "Sharma"));
        assertRefused(putPlayer(token, auctionId, playerId, editPlayerBody(body("2Pac", "Sharma"), 0)),
                "firstName", STARTS_WITH_NUMBER_MESSAGE);
        assertRefused(putPlayer(token, auctionId, playerId, editPlayerBody(body("Rohit", "7Kohli"), 0)),
                "lastName", STARTS_WITH_NUMBER_MESSAGE);
        getPlayer(token, auctionId, playerId)
                .then()
                .body("firstName", equalTo("Rohit"))
                .body("lastName", equalTo("Sharma"))
                .body("version", equalTo(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"  TRUE ", "tRuE", "fAlSe", "12.5", "+91 98765", "1 000", "-5", "0"})
    @Tag("BR-4")
    @Tag("EDGE")
    void wordAndDigitOnlyVariantsAreNotNamesOnAddAndEdit(String value) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        assertRefused(postPlayer(token, auctionId, body(value, null)), "firstName", NOT_A_NAME_MESSAGE);
        assertRefused(postPlayer(token, auctionId, body("Virat", value)), "lastName", NOT_A_NAME_MESSAGE);

        long playerId = createPlayerId(token, auctionId, body("Rohit", "Sharma"));
        assertRefused(putPlayer(token, auctionId, playerId, editPlayerBody(body("Rohit", value), 0)),
                "lastName", NOT_A_NAME_MESSAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"  7 Sharma", "3rd", "0Kumar", "9 "})
    @Tag("BR-4")
    @Tag("EDGE")
    void aLeadingDigitIsFoundAfterTrimming(String value) {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        // "9 " trims to "9", which is digit-only, so it keeps the not-a-name message.
        String expected = value.isBlank() || value.trim().chars().allMatch(Character::isDigit)
                ? NOT_A_NAME_MESSAGE
                : STARTS_WITH_NUMBER_MESSAGE;
        assertRefused(postPlayer(token, auctionId, body(value, null)), "firstName", expected);
        assertRefused(postPlayer(token, auctionId, body("Virat", value)), "lastName", expected);
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void namesWithALetterFirstAreAcceptedEvenWithDigitsOrTheWordsInside() {
        String token = registerAuctioneer();
        String auctionId = createAuctionId(token, validCreateBody());

        for (String[] name : new String[][] {
                {"True Blue", null}, {"Falsetto", "Trueman"}, {"R2D2", "X1"}, {"Kuldeep", "Yadav3"}}) {
            postPlayer(token, auctionId, body(name[0], name[1]))
                    .then()
                    .statusCode(201)
                    .body("firstName", equalTo(name[0]))
                    .body("lastName", name[1] == null ? equalTo(null) : equalTo(name[1]));
        }
        // A blank lastName is still no last name, not a name error.
        postPlayer(token, auctionId, body("Mahi", "   "))
                .then()
                .statusCode(201)
                .body("lastName", equalTo(null));
        listPlayers(token, auctionId).then().body("$[*].firstName", not(hasItem("TRUE")));
    }
}
