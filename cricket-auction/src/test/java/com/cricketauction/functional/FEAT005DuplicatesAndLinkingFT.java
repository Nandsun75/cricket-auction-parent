package com.cricketauction.functional;

import static com.cricketauction.functional.BulkUploadTestHelper.DUPLICATE_PHONE_MESSAGE;
import static com.cricketauction.functional.BulkUploadTestHelper.FULL_HEADER;
import static com.cricketauction.functional.BulkUploadTestHelper.auctioneer;
import static com.cricketauction.functional.BulkUploadTestHelper.errorKeys;
import static com.cricketauction.functional.BulkUploadTestHelper.errors;
import static com.cricketauction.functional.BulkUploadTestHelper.importAndWait;
import static com.cricketauction.functional.BulkUploadTestHelper.players;
import static com.cricketauction.functional.BulkUploadTestHelper.row;
import static com.cricketauction.functional.BulkUploadTestHelper.xlsx;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.assertNotListed;
import static com.cricketauction.functional.PlayerLinkTestHelper.itemFor;
import static com.cricketauction.functional.PlayerTestHelper.createPlayerId;
import static com.cricketauction.functional.TeamTestHelper.createDraftAuction;
import static com.cricketauction.functional.TeamTestHelper.freshPhoneWithLeadingDigit;
import static com.cricketauction.functional.TeamTestHelper.registerUserAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-005 AC-8, AC-9, AC-10 and BR-8 / BR-8a (rev6): a phone already in the auction, or on an earlier row of the
 * file, is a row error on {@code phone}; names never make a duplicate; imported rows with a registered phone are
 * linked to that user (FEAT-021). Phones of registered users are fresh for every test.
 */
@Tag("FEAT-005")
@SuppressWarnings("unchecked")
class FEAT005DuplicatesAndLinkingFT extends FunctionalTestBase {

    @Test
    @Tag("AC-8")
    void phoneOfAnExistingPlayerIsARowErrorButSameNamesImport() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String existingPhone = freshPhoneWithLeadingDigit('9');
        String otherPhone = differentPhone(existingPhone);
        Map<String, Object> rohit = new LinkedHashMap<>();
        rohit.put("firstName", "Rohit");
        rohit.put("lastName", "Sharma");
        rohit.put("role", "BATSMAN");
        rohit.put("phone", existingPhone);
        createPlayerId(a.accessToken(), auctionId, rohit);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Rohit", "Sharma", "Batsman", existingPhone, 2000),
                row("Rohit", "Sharma", "Batsman", null, 2000),
                row("Rohit", "Sharma", "Batsman", otherPhone, 2000)));

        job.then()
                .body("totalRows", equalTo(3))
                .body("importedRows", equalTo(2))
                .body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("2:phone");
        assertThat((String) errors(job).get(0).get("message"))
                .isEqualTo(DUPLICATE_PHONE_MESSAGE)
                .doesNotContainPattern("[0-9]");

        List<Map<String, Object>> rohits = players(a.accessToken(), auctionId).stream()
                .filter(p -> "Rohit".equals(p.get("firstName")) && "Sharma".equals(p.get("lastName")))
                .toList();
        assertThat(rohits).hasSize(3);
        List<Object> phones = new ArrayList<>();
        rohits.forEach(p -> phones.add(p.get("phone")));
        assertThat(phones).containsExactlyInAnyOrder(existingPhone, null, otherPhone);
    }

    @Test
    @Tag("AC-9")
    void repeatedPhoneInsideTheFileFailsOnTheLaterRowOnly() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String phone = freshPhoneWithLeadingDigit('9');
        String other = differentPhone(phone);

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("A", "One", "Batsman", phone, null),
                row("B", "Two", "Bowler", phone, null),
                row("C", "Three", "Bowler", other, null)));

        job.then().body("importedRows", equalTo(2)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("3:phone");
        assertThat((String) errors(job).get(0).get("message")).isEqualTo(DUPLICATE_PHONE_MESSAGE);
        assertThat(players(a.accessToken(), auctionId))
                .extracting(p -> p.get("firstName"))
                .containsExactlyInAnyOrder("A", "C");
    }

    @Test
    @Tag("BR-8")
    @Tag("EDGE")
    void samePhoneThreeTimesImportsOnlyTheFirstRow() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String phone = freshPhoneWithLeadingDigit('8');

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("First", null, "Batsman", phone, null),
                row("Second", null, "Batsman", phone, null),
                row("Third", null, "Batsman", phone, null)));

        job.then().body("importedRows", equalTo(1)).body("failedRows", equalTo(2));
        assertThat(errorKeys(job)).containsExactlyInAnyOrder("3:phone", "4:phone");
        assertThat(players(a.accessToken(), auctionId)).extracting(p -> p.get("firstName")).containsExactly("First");
    }

    @Test
    @Tag("BR-8")
    @Tag("EDGE")
    void numericAndTextCellsOfTheSamePhoneAreDuplicates() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String phone = freshPhoneWithLeadingDigit('7');

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Numeric", null, "Batsman", Long.parseLong(phone), null),
                row("Text", null, "Batsman", phone, null)));

        job.then().body("importedRows", equalTo(1)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("3:phone");
    }

    @Test
    @Tag("BR-8")
    @Tag("EDGE")
    void phoneUsedInAnotherAuctionStillImports() {
        TestUser a = auctioneer();
        String first = createDraftAuction(a);
        String second = createDraftAuction(a);
        String phone = freshPhoneWithLeadingDigit('9');

        importAndWait(a.accessToken(), first, xlsx(FULL_HEADER, row("Same", null, "Batsman", phone, null)))
                .then()
                .body("importedRows", equalTo(1));
        importAndWait(a.accessToken(), second, xlsx(FULL_HEADER, row("Same", null, "Batsman", phone, null)))
                .then()
                .body("importedRows", equalTo(1))
                .body("failedRows", equalTo(0));
    }

    @Test
    @Tag("BR-8")
    @Tag("EDGE")
    void duplicateRowsFromAnEarlierUploadAreRowErrors() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String phone = freshPhoneWithLeadingDigit('6');
        importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, row("Earlier", null, "Bowler", phone, null)));

        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Later", null, "Bowler", phone, null),
                row("Other", null, "Bowler", null, null)));

        job.then().body("importedRows", equalTo(1)).body("failedRows", equalTo(1));
        assertThat(errorKeys(job)).containsExactly("2:phone");
    }

    @Test
    @Tag("AC-10")
    void importedRowWithARegisteredPhoneLinksThatUser() {
        TestUser a = auctioneer();
        TestUser p = registerUserAccount("Virat", "Player");
        TestUser stranger = registerUserAccount("Nobody", "Linked");
        String auctionId = createDraftAuction(a);
        String unregistered = unregisteredPhone(p.phone());

        assertNotListed(p, auctionId);
        Response job = importAndWait(a.accessToken(), auctionId, xlsx(
                FULL_HEADER,
                row("Virat", null, "Batsman", p.phone(), null),
                row("Ghost", null, "Bowler", unregistered, null)));
        job.then().body("importedRows", equalTo(2));

        assertListed(p, auctionId);
        Map<String, Object> item = itemFor(p, auctionId);
        assertThat((List<Object>) item.get("myRoles")).contains("PLAYER");
        assertNotListed(stranger, auctionId);
    }

    @Test
    @Tag("AC-10")
    @Tag("EDGE")
    void registeredPhoneTypedAsANumericCellAlsoLinks() {
        TestUser a = auctioneer();
        TestUser p = registerUserAccount("Numeric", "Player");
        String auctionId = createDraftAuction(a);

        importAndWait(a.accessToken(), auctionId, xlsx(
                        FULL_HEADER, row("Numeric", null, "Batsman", Long.parseLong(p.phone()), null)))
                .then()
                .body("importedRows", equalTo(1));

        assertThat((List<Object>) itemFor(p, auctionId).get("myRoles")).contains("PLAYER");
    }

    @Test
    @Tag("BR-8a")
    @Tag("EDGE")
    void rowWhosePhoneOnlyResemblesARegisteredNumberLinksNobody() {
        TestUser a = auctioneer();
        TestUser p = registerUserAccount("Short", "Phone");
        String auctionId = createDraftAuction(a);
        // Same last nine digits with a leading 0: not a mobile number (^[6-9][0-9]{9}$), so nobody is linked.
        String zeroLed = "0" + p.phone().substring(1);

        importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, row("Zero", null, "Batsman", zeroLed, null)))
                .then()
                .body("importedRows", equalTo(1));

        assertNotListed(p, auctionId);
    }

    @Test
    @Tag("BR-8a")
    @Tag("EDGE")
    void laterRegistrationLinksABulkImportedRow() {
        TestUser a = auctioneer();
        String auctionId = createDraftAuction(a);
        String phone = freshPhoneWithLeadingDigit('9');
        importAndWait(a.accessToken(), auctionId, xlsx(FULL_HEADER, row("Future", null, "Batsman", phone, null)))
                .then()
                .body("importedRows", equalTo(1));

        TestUser later = TeamTestHelper.registerUserAccountWithPhone("Future", "User", phone);

        assertThat((List<Object>) itemFor(later, auctionId).get("myRoles")).contains("PLAYER");
    }

    private static String differentPhone(String phone) {
        String other;
        do {
            other = freshPhoneWithLeadingDigit('9');
        } while (Objects.equals(other, phone));
        return other;
    }

    /** A fresh 10-digit mobile number that no test registers (random, different from {@code avoid}). */
    private static String unregisteredPhone(String avoid) {
        return differentPhone(avoid);
    }
}
