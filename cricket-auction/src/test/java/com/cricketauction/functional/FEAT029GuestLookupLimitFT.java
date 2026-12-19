package com.cricketauction.functional;

import static com.cricketauction.functional.GuestTestHelper.freshGuest;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-029 BR-4 / AC-6: a guest's lookups of users by phone (FEAT-022, GET /api/v1/users/lookup) are limited to 50
 * a day (429 LOOKUP_RATE_LIMITED). Each test uses a fresh guest, so the daily count starts at zero. Every lookup
 * here finds a registered user (200), so the count does not depend on whether failed lookups count.
 */
@Tag("FEAT-029")
class FEAT029GuestLookupLimitFT extends FunctionalTestBase {

    private static final int DAILY_LOOKUPS = 50;

    private static String registeredPhone() {
        String phone = freshPhone();
        registerUser("Vikram", "Singh", phone).then().statusCode(201);
        return phone;
    }

    private static void lookUpOk(String token, String phone, int times) {
        for (int i = 1; i <= times; i++) {
            Response r = lookupUser(token, phone);
            assertThat(r.statusCode()).as("lookup %d of %d: %s", i, times, r.asString()).isEqualTo(200);
        }
    }

    @Test
    @Tag("AC-6")
    void guestsFiftyFirstLookupOfTheDayIsRateLimited() {
        String phone = registeredPhone();
        String guest = freshGuest().accessToken();
        lookUpOk(guest, phone, DAILY_LOOKUPS);

        Response refused = lookupUser(guest, phone);

        assertProblem(refused, 429, "LOOKUP_RATE_LIMITED");
        assertThat(refused.asString()).doesNotContain(phone);
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void lookupsBeyondTheLimitKeepBeingRefused() {
        String phone = registeredPhone();
        String guest = freshGuest().accessToken();
        lookUpOk(guest, phone, DAILY_LOOKUPS);

        assertProblem(lookupUser(guest, phone), 429, "LOOKUP_RATE_LIMITED");
        assertProblem(lookupUser(guest, freshPhone()), 429, "LOOKUP_RATE_LIMITED");
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void theFiftiethLookupStillSucceeds() {
        String phone = registeredPhone();
        String guest = freshGuest().accessToken();
        lookUpOk(guest, phone, DAILY_LOOKUPS - 1);

        lookupUser(guest, phone).then().statusCode(200).body("firstName", equalTo("Vikram"));
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void theLimitIsPerGuestSoAnotherGuestCanStillLookUp() {
        String phone = registeredPhone();
        String exhausted = freshGuest().accessToken();
        lookUpOk(exhausted, phone, DAILY_LOOKUPS);
        assertProblem(lookupUser(exhausted, phone), 429, "LOOKUP_RATE_LIMITED");

        lookupUser(freshGuest().accessToken(), phone).then().statusCode(200).body("firstName", equalTo("Vikram"));
    }

    @Test
    @Tag("BR-4")
    @Tag("EDGE")
    void aRegisteredUserIsNotLimitedToFiftyLookups() {
        String phone = registeredPhone();
        String registered = registerUser("Asha", "Rao", freshPhone()).then().statusCode(201).extract().path("accessToken");

        lookUpOk(registered, phone, DAILY_LOOKUPS + 1);
    }
}
