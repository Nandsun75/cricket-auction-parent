package com.cricketauction.functional;

import static com.cricketauction.functional.GuestTestHelper.guestBody;
import static com.cricketauction.functional.GuestTestHelper.postGuest;
import static com.cricketauction.functional.OwnerInvitationTestHelper.letters;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-029 AC-8 / BR-1 (Q64, Q68): firstName (required) and lastName (optional) are one word of letters, 1 to 100
 * characters, trimmed; invalid input is 400 VALIDATION_FAILED naming the field.
 */
@Tag("FEAT-029")
class FEAT029GuestNameRuleFT extends FunctionalTestBase {

    private static void assertRejected(Response response, String field) {
        assertProblem(response, 400, "VALIDATION_FAILED");
        response.then().body("fieldErrors[*].field", hasItem(field));
    }

    @Test
    @Tag("AC-8")
    void firstNameOf101CharactersIsRejected() {
        assertRejected(postGuest(guestBody(letters(101), null)), "firstName");
    }

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void firstNameOfExactly100CharactersIsAccepted() {
        postGuest(guestBody(letters(100), null)).then().statusCode(201).body("guest", equalTo(true));
    }

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void firstNameOfOneCharacterIsAccepted() {
        postGuest(guestBody("R", null)).then().statusCode(201);
    }

    @Test
    @Tag("AC-8")
    void twoWordFirstNameIsRejected() {
        assertRejected(postGuest(guestBody("Sai Kiran", null)), "firstName");
    }

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void firstNameIsTrimmedBeforeTheLengthCheck() {
        postGuest(guestBody("  " + letters(100) + "  ", null)).then().statusCode(201);
        postGuest(guestBody("  Ravi  ", null)).then().statusCode(201);
    }

    @Test
    @Tag("BR-1")
    void lastNameOf101CharactersIsRejectedAnd100IsAccepted() {
        assertRejected(postGuest(guestBody("Ravi", letters(101))), "lastName");
        postGuest(guestBody("Ravi", letters(100))).then().statusCode(201);
    }

    @Test
    @Tag("BR-1")
    void twoWordLastNameIsRejected() {
        assertRejected(postGuest(guestBody("Ravi", "Kumar Reddy")), "lastName");
    }
}
