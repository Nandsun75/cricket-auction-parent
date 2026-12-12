package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** FEAT-001 "Register with mobile number + OTP": POST /api/v1/auth/register (request a code). */
@Tag("FEAT-001")
class FEAT001RegisterRequestFT extends FunctionalTestBase {

    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private static String letters(int n) {
        return "a".repeat(n);
    }

    // ------------------------------------------------------------------ AC-1

    @Test
    @Tag("AC-1")
    void newNumberGetsChallengeAndExactlyOneCodeIsIssued() {
        String phone = freshPhone();

        Response response = postRegister(registerBody("Ravi", "Kumar", phone));

        response.then()
                .statusCode(202)
                .body("challengeId", matchesPattern(UUID_PATTERN))
                .body("expiresIn", equalTo(300))
                .body("resendAfter", equalTo(30));
        List<String> codes = codesFor(phone);
        assertThat(codes).hasSize(1);
        assertThat(codes.get(0)).matches("[0-9]{6}");
        assertThat(response.asString()).doesNotContain(codes.get(0));
    }

    @Test
    @Tag("AC-1")
    void responseNeverContainsCodeOrPhone() {
        String phone = freshPhone();

        Response response = postRegister(registerBody("Ravi", "Kumar", phone));

        assertThat(response.asString()).doesNotContain(phone);
        assertThat(response.asString()).doesNotContainIgnoringCase("code\"");
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void requestIdHeaderIsEchoed() {
        given().contentType(ContentType.JSON)
                .header("X-Request-Id", "ft-feat001-1")
                .body(registerBody("Ravi", "Kumar", freshPhone()))
                .post(REGISTER)
                .then()
                .statusCode(202)
                .header("X-Request-Id", equalTo("ft-feat001-1"));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void lastNameIsOptionalWhenRequestingACode() {
        String phone = freshPhone();
        postRegister(registerBody("Ravi", null, phone)).then().statusCode(202);
        assertThat(codesFor(phone)).hasSize(1);
    }

    // ------------------------------------------------------------------ AC-2

    @ParameterizedTest
    @Tag("AC-2")
    @ValueSource(
            strings = {
                "+919876543210",
                "919876543210",
                "09876543210",
                "98765 43210",
                "98765-43210",
                "987654321",
                "98765432101",
                "5876543210",
                "",
                " 9876543210",
                "9876543210 ",
                "0987654321",
                "٩٨٧٦٥٤٣٢١٠",
                "abcdefghij"
            })
    @NullSource
    void invalidPhoneIsRejected(String phone) {
        long before = outboxLineCount();

        Map<String, Object> body = registerBody("Ravi", "Kumar", phone);
        postRegister(body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"))
                .body("requestId", notNullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-2")
    void missingPhoneIsRejected() {
        long before = outboxLineCount();
        Map<String, Object> body = new HashMap<>();
        body.put("firstName", "Ravi");
        body.put("lastName", "Kumar");

        postRegister(body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"))
                .body("requestId", notNullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @ParameterizedTest
    @Tag("AC-2")
    @Tag("EDGE")
    @ValueSource(strings = {"6000000000", "7000000000", "8000000000", "9999999999"})
    void firstDigitSixToNineIsAccepted(String phone) {
        // the number may already exist in a shared DB; /register never refuses a known number (BR-5)
        postRegister(registerBody("Ravi", "Kumar", phone)).then().statusCode(anyOf202Or429());
    }

    @ParameterizedTest
    @Tag("AC-2")
    @Tag("EDGE")
    @ValueSource(strings = {"5999999999", "1234567890", "0000000000"})
    void firstDigitZeroToFiveIsRejected(String phone) {
        postRegister(registerBody("Ravi", "Kumar", phone))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    // ------------------------------------------------------------------ AC-3

    @ParameterizedTest
    @Tag("AC-3")
    @ValueSource(strings = {"", "   ", "Sai Kiran", "K.Rahul", "D'Souza", "Ravi-K", "Ravi1"})
    @NullSource
    void invalidFirstNameIsRejected(String firstName) {
        String phone = freshPhone();
        Map<String, Object> body = registerBody(firstName, "Kumar", phone);

        postRegister(body)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        assertThat(codesFor(phone)).isEmpty();
    }

    @Test
    @Tag("AC-3")
    void missingFirstNameIsRejected() {
        String phone = freshPhone();
        Map<String, Object> body = new HashMap<>();
        body.put("lastName", "Kumar");
        body.put("phone", phone);

        postRegister(body)
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        assertThat(codesFor(phone)).isEmpty();
    }

    @Test
    @Tag("AC-3")
    void firstNameOf101LettersIsRejected() {
        String phone = freshPhone();

        postRegister(registerBody(letters(101), "Kumar", phone))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        assertThat(codesFor(phone)).isEmpty();
    }

    @ParameterizedTest
    @Tag("AC-3")
    @ValueSource(strings = {"Kumar Rao", "Kumar1", "Kumar-Rao", "Kumar.", "D'Souza"})
    void invalidLastNameIsRejected(String lastName) {
        String phone = freshPhone();

        postRegister(registerBody("Ravi", lastName, phone))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("lastName"));

        assertThat(codesFor(phone)).isEmpty();
    }

    @Test
    @Tag("AC-3")
    void lastNameOf101LettersIsRejected() {
        String phone = freshPhone();

        postRegister(registerBody("Ravi", letters(101), phone))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("lastName"));

        assertThat(codesFor(phone)).isEmpty();
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void namesOfExactly100LettersAreAccepted() {
        String phone = freshPhone();

        postRegister(registerBody(letters(100), letters(100), phone)).then().statusCode(202);

        assertThat(codesFor(phone)).hasSize(1);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void namesAreTrimmedBeforeValidation() {
        String phone = freshPhone();

        postRegister(registerBody("  Ravi  ", "  Kumar ", phone)).then().statusCode(202);

        assertThat(codesFor(phone)).hasSize(1);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void hundredLettersPlusSurroundingSpacesIsAcceptedBecauseTrimmedFirst() {
        String phone = freshPhone();

        postRegister(registerBody("  " + letters(100) + "  ", null, phone)).then().statusCode(202);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void unicodeLettersWithCombiningMarksAreAccepted() {
        String phone = freshPhone();

        postRegister(registerBody("रवि", "कुमार", phone)).then().statusCode(202);

        assertThat(codesFor(phone)).hasSize(1);
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void emojiInNameIsRejected() {
        String phone = freshPhone();

        postRegister(registerBody("Ravi😀", "Kumar", phone))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("firstName"));

        assertThat(codesFor(phone)).isEmpty();
    }

    // ------------------------------------------------------------------ AC-21

    @Test
    @Tag("AC-21")
    void invalidNameAndInvalidPhoneTogetherListBothFields() {
        long before = outboxLineCount();

        postRegister(registerBody("Sai Kiran", "Kumar", "+919876543210"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItems("firstName", "phone"));

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("AC-21")
    void unknownFieldIsIgnoredSoOnlyThePhoneFails() {
        Map<String, Object> body = registerBody("Ravi", "Kumar", "+919876543210");
        body.put("username", "ravi");

        postRegister(body).then().statusCode(400).body("errorCode", equalTo("INVALID_PHONE_NUMBER"));
    }

    @Test
    @Tag("AC-21")
    void unknownFieldIsIgnoredOnAValidRequest() {
        String phone = freshPhone();
        Map<String, Object> body = registerBody("Ravi", "Kumar", phone);
        body.put("username", "ravi");
        body.put("password", "secret123");
        body.put("city", "Hyderabad");

        postRegister(body).then().statusCode(202);

        assertThat(codesFor(phone)).hasSize(1);
    }

    @Test
    @Tag("AC-21")
    @Tag("EDGE")
    void everyFailingFieldIsListedWhenAllThreeAreWrong() {
        postRegister(registerBody("Sai Kiran", "Kumar Rao", "123"))
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItems("firstName", "lastName", "phone"));
    }

    // ------------------------------------------------------------------ BR-2 public endpoint

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void registerNeedsNoAuthorizationHeader() {
        // BR-2: public. Same call as AC-1, explicitly without any Authorization header.
        postRegister(registerBody("Ravi", "Kumar", freshPhone())).then().statusCode(202);
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void errorsAreProblemJsonWithRequestId() {
        given().contentType(ContentType.JSON)
                .header("X-Request-Id", "ft-feat001-2")
                .body(registerBody("Ravi", "Kumar", "123"))
                .post(REGISTER)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .header("X-Request-Id", equalTo("ft-feat001-2"))
                .body("requestId", equalTo("ft-feat001-2"))
                .body("errorCode", not(equalTo(null)));
    }

    // The story does not define the status for malformed transport input: only the generic contract
    // ("errors are RFC 7807 problem details with errorCode and requestId", 4xx and never a code) is asserted.

    @Test
    @Tag("EDGE")
    void invalidJsonIsAProblemDetailsClientError() {
        long before = outboxLineCount();

        given().contentType(ContentType.JSON)
                .body("{ not json")
                .post(REGISTER)
                .then()
                .statusCode(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.greaterThanOrEqualTo(400), org.hamcrest.Matchers.lessThan(500)))
                .contentType("application/problem+json")
                .body("errorCode", notNullValue())
                .body("requestId", notNullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("EDGE")
    void emptyBodyIsAProblemDetailsClientError() {
        long before = outboxLineCount();

        given().contentType(ContentType.JSON)
                .post(REGISTER)
                .then()
                .statusCode(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.greaterThanOrEqualTo(400), org.hamcrest.Matchers.lessThan(500)))
                .contentType("application/problem+json")
                .body("errorCode", notNullValue())
                .body("requestId", notNullValue());

        assertThat(outboxLineCount()).isEqualTo(before);
    }

    @Test
    @Tag("EDGE")
    void wrongContentTypeIsAProblemDetailsClientError() {
        String phone = freshPhone();

        given().contentType(ContentType.TEXT)
                .body("firstName=Ravi&phone=" + phone)
                .post(REGISTER)
                .then()
                .statusCode(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.greaterThanOrEqualTo(400), org.hamcrest.Matchers.lessThan(500)))
                .contentType("application/problem+json")
                .body("errorCode", notNullValue())
                .body("requestId", notNullValue());

        assertThat(codesFor(phone)).isEmpty();
    }

    private static org.hamcrest.Matcher<Integer> anyOf202Or429() {
        return org.hamcrest.Matchers.anyOf(equalTo(202), equalTo(429));
    }
}
