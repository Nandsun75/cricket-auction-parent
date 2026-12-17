package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FEAT-022 "User lookup by phone": GET /api/v1/users/lookup?phone={10 digits} under the default
 * configuration. Covers AC-1..AC-9 (expired-token cases are in FEAT022ExpiredAccessFT; final_log
 * phone masking and user.lookup event checks are in FEAT022FinalLogFT).
 */
@Tag("FEAT-022")
class FEAT022UserLookupFT extends FunctionalTestBase {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static String freshPhoneStartingWith(int firstDigit) {
        StringBuilder sb = new StringBuilder();
        sb.append(firstDigit);
        for (int i = 0; i < 9; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    private static Response registerAndAssertCreated(String firstName, String lastName, String phone) {
        Response response = registerUser(firstName, lastName, phone);
        response.then().statusCode(201);
        return response;
    }

    private static String accessTokenOf(String firstName, String lastName, String phone) {
        return registerAndAssertCreated(firstName, lastName, phone).path("accessToken");
    }

    // ------------------------------------------------------------------ AC-1 & AC-7 (found, no extra data)

    @Test
    @Tag("AC-1")
    @Tag("AC-7")
    void registeredUserWithFirstAndLastNameIsFoundWithExactContract() {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        Response response = lookupUser(callerToken, phoneR);

        response.then()
                .statusCode(200)
                .contentType(ContentType.JSON)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys("firstName", "lastName");
        assertThat(response.asString()).doesNotContain(phoneR).doesNotContain("+91");
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void unicodeAndMaxLengthNamesRoundTripThroughLookup() {
        String unicodePhone = freshPhone();
        registerAndAssertCreated("  रवि  ", "  कुमार  ", unicodePhone);
        String maxLenPhone = freshPhone();
        String hundredA = "a".repeat(100);
        String hundredB = "b".repeat(100);
        registerAndAssertCreated(hundredA, hundredB, maxLenPhone);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        lookupUser(callerToken, unicodePhone)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("रवि"))
                .body("lastName", equalTo("कुमार"));

        lookupUser(callerToken, maxLenPhone)
                .then()
                .statusCode(200)
                .body("firstName", equalTo(hundredA))
                .body("lastName", equalTo(hundredB));
    }

    @ParameterizedTest
    @Tag("AC-1")
    @Tag("EDGE")
    @ValueSource(ints = {6, 7, 8, 9})
    void registeredNumbersStartingWithSixThroughNineAreFound(int firstDigit) {
        String phone = freshPhoneStartingWith(firstDigit);
        registerAndAssertCreated("Vikram", "Singh", phone);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        lookupUser(callerToken, phone)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Vikram"))
                .body("lastName", equalTo("Singh"));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void lookupWorksWithRefreshedAccessToken() {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);
        Response callerSession = registerAndAssertCreated("Asha", "Rao", freshPhone());
        String refreshedAccess =
                refresh(callerSession.path("refreshToken")).then().statusCode(200).extract().path("accessToken");

        lookupUser(refreshedAccess, phoneR)
                .then()
                .statusCode(200)
                .body("firstName", equalTo("Ravi"))
                .body("lastName", equalTo("Kumar"));
    }

    @Test
    @Tag("AC-1")
    @Tag("EDGE")
    void extraUnknownQueryParameterIsIgnored() {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        Response response = given().auth()
                .oauth2(callerToken)
                .queryParam("phone", phoneR)
                .queryParam("extra", "ignored")
                .get(USER_LOOKUP);

        response.then().statusCode(200).body("firstName", equalTo("Ravi")).body("lastName", equalTo("Kumar"));
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys("firstName", "lastName");
    }

    // ------------------------------------------------------------------ AC-2 (no last name)

    @Test
    @Tag("AC-2")
    @Tag("AC-7")
    void registeredUserWithoutLastNameReturnsExplicitNullLastName() {
        String phoneS = freshPhone();
        registerAndAssertCreated("Suresh", null, phoneS);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        Response response = lookupUser(callerToken, phoneS);

        response.then()
                .statusCode(200)
                .contentType(ContentType.JSON)
                .body("firstName", equalTo("Suresh"))
                .body("lastName", nullValue());
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys("firstName", "lastName");
        assertThat(body.get("lastName")).isNull();
    }

    @Test
    @Tag("AC-2")
    @Tag("EDGE")
    void registeredUserWithBlankLastNameReturnsNullLastName() {
        String phone = freshPhone();
        registerAndAssertCreated("Kiran", "   ", phone);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        Response response = lookupUser(callerToken, phone);

        response.then().statusCode(200).body("firstName", equalTo("Kiran")).body("lastName", nullValue());
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys("firstName", "lastName");
    }

    // ------------------------------------------------------------------ AC-3 (not registered & unverified)

    @Test
    @Tag("AC-3")
    void unregisteredPhoneReturns404ProblemDetailsWithoutLeakingPhone() {
        String phoneU = freshPhone();
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        Response response = lookupUser(callerToken, phoneU);

        response.then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("type", equalTo("https://cricketauction.dev/problems/phone-not-registered"))
                .body("title", equalTo("Not Found"))
                .body("status", equalTo(404))
                .body("detail", equalTo("No registered user has this mobile number."))
                .body("errorCode", equalTo("PHONE_NOT_REGISTERED"))
                .body("requestId", notNullValue());
        assertThat(response.asString()).doesNotContain(phoneU);
    }

    @Test
    @Tag("AC-3")
    void unverifiedRegistrationRemains404UntilVerifiedThenReturns200() {
        String phoneU = freshPhone();
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        // Step 1: never registered -> 404
        lookupUser(callerToken, phoneU)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHONE_NOT_REGISTERED"))
                .body("requestId", notNullValue());

        // Step 2: requested OTP (202) but not verified -> still 404
        String challengeId = requestCode("Arjun", "Mehta", phoneU);
        lookupUser(callerToken, phoneU)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHONE_NOT_REGISTERED"))
                .body("requestId", notNullValue());

        // Step 3: after verification (201) -> 200 with U's names
        verify(challengeId, latestCode(phoneU)).then().statusCode(201);
        Response found = lookupUser(callerToken, phoneU);
        found.then()
                .statusCode(200)
                .body("firstName", equalTo("Arjun"))
                .body("lastName", equalTo("Mehta"));
        Map<String, Object> foundBody = found.path("$");
        assertThat(foundBody).containsOnlyKeys("firstName", "lastName");
    }

    @Test
    @Tag("AC-3")
    @Tag("EDGE")
    void exhaustedUnverifiedChallengeStillLeavesPhoneUnregistered() {
        String phoneU = freshPhone();
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());
        String challengeId = requestCode("Deepak", "Verma", phoneU);
        String wrong = wrongCodeFor(latestCode(phoneU));
        for (int i = 0; i < 3; i++) {
            verify(challengeId, wrong).then().statusCode(401);
        }

        lookupUser(callerToken, phoneU)
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("PHONE_NOT_REGISTERED"));
    }

    // ------------------------------------------------------------------ AC-4 (own number)

    @Test
    @Tag("AC-4")
    @Tag("AC-7")
    void callerCanLookUpOwnNumber() {
        String phoneA = freshPhone();
        String tokenA = accessTokenOf("Asha", "Rao", phoneA);

        Response response = lookupUser(tokenA, phoneA);

        response.then()
                .statusCode(200)
                .contentType(ContentType.JSON)
                .body("firstName", equalTo("Asha"))
                .body("lastName", equalTo("Rao"));
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys("firstName", "lastName");
    }

    @Test
    @Tag("AC-4")
    @Tag("EDGE")
    void callerWithoutLastNameCanLookUpOwnNumber() {
        String phoneA = freshPhone();
        String tokenA = accessTokenOf("Meera", null, phoneA);

        Response response = lookupUser(tokenA, phoneA);

        response.then().statusCode(200).body("firstName", equalTo("Meera")).body("lastName", nullValue());
        Map<String, Object> body = response.path("$");
        assertThat(body).containsOnlyKeys("firstName", "lastName");
    }

    // ------------------------------------------------------------------ AC-5 (phone format validation)

    @Test
    @Tag("AC-5")
    void missingPhoneQueryParamIsValidationFailed() {
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        lookupUserWithoutPhone(callerToken)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("phone"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-5")
    void emptyPhoneQueryParamIsValidationFailed() {
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        lookupUser(callerToken, "")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("phone"))
                .body("requestId", notNullValue());
    }

    @ParameterizedTest
    @Tag("AC-5")
    @ValueSource(
            strings = {
                "+919876500001",
                "98765 00001",
                "987650000",
                "98765000011",
                "5876500001",
                "abcdefghij",
                "   ",
                "0987654321",
                "1234567890",
                "4999999999",
                "09876543210",
                "919876543210",
                "98765-00001",
                "987650000a",
                "98765000.1",
                "٩٨٧٦٥٤٣٢١٠",
                "९८७६५४३२१०",
                "98765000019876500001"
            })
    void malformedPhoneIsValidationFailedNamingPhone(String badPhone) {
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        lookupUser(callerToken, badPhone)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("phone"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-5")
    @Tag("EDGE")
    void registeredPhoneWithPlus91OrSurroundingSpacesIsRejectedNotNormalized() {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        for (String variant : List.of("+91" + phoneR, " " + phoneR, phoneR + " ")) {
            lookupUser(callerToken, variant)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errorCode", equalTo("VALIDATION_FAILED"))
                    .body("fieldErrors[*].field", hasItem("phone"));
        }
    }

    // ------------------------------------------------------------------ AC-6 (authentication / tokens)

    @Test
    @Tag("AC-6")
    void missingAuthorizationHeaderIsUnauthenticated() {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);

        given().queryParam("phone", phoneR)
                .get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @ParameterizedTest
    @Tag("AC-6")
    @ValueSource(strings = {"Bearer abc.def.ghi", "Bearer ", "Bearer", "Basic dXNlcjpwYXNz", "not-a-bearer"})
    void malformedOrWrongSchemeAuthorizationHeaderIsUnauthenticated(String authHeader) {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);

        given().header("Authorization", authHeader)
                .queryParam("phone", phoneR)
                .get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void refreshTokenUsedAsBearerIsUnauthenticated() {
        String phoneR = freshPhone();
        Response reg = registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String refreshToken = reg.path("refreshToken");

        given().auth()
                .oauth2(refreshToken)
                .queryParam("phone", phoneR)
                .get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-6")
    @Tag("EDGE")
    void forgedSignatureAlteredPayloadAndWrongIssuerTokensAreUnauthenticated() throws Exception {
        String phoneR = freshPhone();
        Response reg = registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String realJwt = reg.path("accessToken");
        Claims real = jwtPayload(realJwt);
        long now = System.currentTimeMillis() / 1000;

        // 1. Signed with a different secret key
        String wrongKeyJwt = signedToken(
                "some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + real.str("sub") + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + real.str("iss")
                        + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        lookupUser(wrongKeyJwt, phoneR)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        // 2. Altered payload with original signature
        String[] parts = realJwt.split("\\.");
        String alteredPayload = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(real.raw()
                        .replace(real.str("sub"), UUID.randomUUID().toString())
                        .getBytes(StandardCharsets.UTF_8));
        String alteredJwt = parts[0] + "." + alteredPayload + "." + parts[2];
        lookupUser(alteredJwt, phoneR)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // 3. Signed with this context's JWT_SECRET but wrong issuer
        String wrongIssJwt = signedToken(
                JWT_SECRET,
                "{\"sub\":\"" + real.str("sub") + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"https://evil.example\""
                        + ",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        lookupUser(wrongIssJwt, phoneR)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    // ------------------------------------------------------------------ AC-8 (no rate limit, E1-Q98)

    @Test
    @Tag("AC-8")
    void thirtyRapidLookupsOfDifferentNumbersAreNeverRateLimited() {
        String callerPhone = freshPhone();
        String callerToken = accessTokenOf("Asha", "Rao", callerPhone);
        Set<String> used = new HashSet<>();
        used.add(callerPhone);

        // 5 registered users + 25 distinct unregistered numbers = 30 distinct lookups
        Map<String, String> registeredFirstNames = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) {
            String phone = nextDistinctPhone(used);
            String firstName = "Player" + (char) ('A' + i);
            registerAndAssertCreated(firstName, "Test", phone);
            registeredFirstNames.put(phone, firstName);
        }
        List<String> unregistered = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            unregistered.add(nextDistinctPhone(used));
        }

        // Interleave registered and unregistered lookups (30 rapid calls)
        List<String> registeredList = new ArrayList<>(registeredFirstNames.keySet());
        for (int i = 0; i < 30; i++) {
            if (i % 6 == 0) {
                String phone = registeredList.get(i / 6);
                Response r = lookupUser(callerToken, phone);
                assertThat(r.statusCode()).as("lookup %d (registered)", i).isEqualTo(200);
                r.then().body("firstName", equalTo(registeredFirstNames.get(phone))).body("lastName", equalTo("Test"));
            } else {
                int uIdx = i - (i / 6) - 1;
                String phone = unregistered.get(uIdx);
                Response r = lookupUser(callerToken, phone);
                assertThat(r.statusCode()).as("lookup %d (unregistered)", i).isEqualTo(404);
                r.then().body("errorCode", equalTo("PHONE_NOT_REGISTERED"));
            }
        }
    }

    @Test
    @Tag("AC-8")
    @Tag("EDGE")
    void concurrentAndRepeatedLookupsSucceedWithoutSideEffects() throws Exception {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String phoneU = freshPhone();
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                String target = (i % 2 == 0) ? phoneR : phoneU;
                Callable<Response> call = () -> {
                    go.await();
                    return lookupUser(callerToken, target);
                };
                futures.add(pool.submit(call));
            }
            go.countDown();
            for (int i = 0; i < 10; i++) {
                Response r = futures.get(i).get();
                if (i % 2 == 0) {
                    r.then().statusCode(200).body("firstName", equalTo("Ravi")).body("lastName", equalTo("Kumar"));
                } else {
                    r.then().statusCode(404).body("errorCode", equalTo("PHONE_NOT_REGISTERED"));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ AC-9 (check order)

    @Test
    @Tag("AC-9")
    void missingOrMalformedTokenWithInvalidPhoneReturns401Not400() {
        given().queryParam("phone", "abc")
                .get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        given().get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        given().header("Authorization", "Bearer abc.def.ghi")
                .queryParam("phone", "abc")
                .get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-9")
    void validTokenWithInvalidPhoneReturns400Not404() {
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        lookupUser(callerToken, "abc")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("fieldErrors[*].field", hasItem("phone"))
                .body("requestId", notNullValue());
    }

    // ------------------------------------------------------------------ Observability

    @Test
    @Tag("EDGE")
    void requestIdHeaderIsEchoedOnSuccessAndErrors() {
        String phoneR = freshPhone();
        registerAndAssertCreated("Ravi", "Kumar", phoneR);
        String callerToken = accessTokenOf("Asha", "Rao", freshPhone());

        given().auth()
                .oauth2(callerToken)
                .header("X-Request-Id", "ft-feat022-200")
                .queryParam("phone", phoneR)
                .get(USER_LOOKUP)
                .then()
                .statusCode(200)
                .header("X-Request-Id", equalTo("ft-feat022-200"));

        given().auth()
                .oauth2(callerToken)
                .header("X-Request-Id", "ft-feat022-404")
                .queryParam("phone", freshPhone())
                .get(USER_LOOKUP)
                .then()
                .statusCode(404)
                .header("X-Request-Id", equalTo("ft-feat022-404"))
                .body("requestId", equalTo("ft-feat022-404"));

        given().auth()
                .oauth2(callerToken)
                .header("X-Request-Id", "ft-feat022-400")
                .queryParam("phone", "abc")
                .get(USER_LOOKUP)
                .then()
                .statusCode(400)
                .header("X-Request-Id", equalTo("ft-feat022-400"))
                .body("requestId", equalTo("ft-feat022-400"));

        given().header("X-Request-Id", "ft-feat022-401")
                .queryParam("phone", phoneR)
                .get(USER_LOOKUP)
                .then()
                .statusCode(401)
                .header("X-Request-Id", equalTo("ft-feat022-401"))
                .body("requestId", equalTo("ft-feat022-401"));
    }

    // ------------------------------------------------------------------ helpers

    private static String nextDistinctPhone(Set<String> used) {
        String phone;
        do {
            phone = freshPhone();
        } while (!used.add(phone));
        return phone;
    }

    private static String signedToken(String key, String payloadJson) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = enc.encodeToString(mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return header + "." + payload + "." + sig;
    }
}
