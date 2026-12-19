package com.cricketauction.functional;

import static com.cricketauction.functional.GuestTestHelper.freshGuest;
import static com.cricketauction.functional.StartAuctionTestHelper.assertProblem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-029 AC-9 / BR-4 (Q67): every lookup with a valid phone counts towards a guest's 50 a day, found (200) or not
 * found (404 PHONE_NOT_REGISTERED); an invalid phone (400) does not. A fresh guest per test.
 */
@Tag("FEAT-029")
class FEAT029GuestLookupCountFT extends FunctionalTestBase {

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
    @Tag("AC-9")
    void anUnregisteredValidNumberCountsAsThe50thLookup() {
        String phone = registeredPhone();
        String guest = freshGuest().accessToken();
        lookUpOk(guest, phone, 49);

        assertProblem(lookupUser(guest, freshPhone()), 404, "PHONE_NOT_REGISTERED");

        assertProblem(lookupUser(guest, phone), 429, "LOOKUP_RATE_LIMITED");
    }

    @Test
    @Tag("AC-9")
    void manyNotFoundLookupsUseUpTheFifty() {
        String phone = registeredPhone();
        String guest = freshGuest().accessToken();
        for (int i = 1; i <= 50; i++) {
            Response r = lookupUser(guest, freshPhone());
            assertThat(r.statusCode()).as("lookup %d: %s", i, r.asString()).isEqualTo(404);
        }

        assertProblem(lookupUser(guest, phone), 429, "LOOKUP_RATE_LIMITED");
    }

    @Test
    @Tag("AC-9")
    void invalidPhonesAreRefusedWith400AndDoNotCount() {
        String phone = registeredPhone();
        String guest = freshGuest().accessToken();
        lookUpOk(guest, phone, 49);

        for (String bad : new String[] {"abc", "987650000a", "98765000019876500001"}) {
            assertProblem(lookupUser(guest, bad), 400, "VALIDATION_FAILED");
            lookupUser(guest, bad).then().body("fieldErrors[*].field", hasItem("phone"));
        }

        lookupUser(guest, phone).then().statusCode(200);
        assertProblem(lookupUser(guest, phone), 429, "LOOKUP_RATE_LIMITED");
    }
}
