package com.cricketauction.functional;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * FEAT-012 AC-14: signature and issuer checks on the access token: re-signed with another key, payload
 * altered without re-signing, and correctly signed with this test context's own key but a wrong iss.
 */
@Tag("FEAT-012")
class FEAT012ForgedTokenFT extends FunctionalTestBase {

    @Test
    @Tag("AC-14")
    void aTokenResignedWithAnotherKeyIsUnauthenticated() throws Exception {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r = registration.path("refreshToken");

        String forged = signedToken("some-other-key-that-is-long-enough-for-hs256-1234567890",
                "{\"sub\":\"" + UUID.randomUUID() + "\",\"roles\":[\"AUCTIONEER\"],\"iss\":\"" + realIss(registration) + "\"}");

        logout(forged, r)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());
    }

    @Test
    @Tag("AC-14")
    void aTokenWithAnAlteredPayloadIsUnauthenticated() {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r = registration.path("refreshToken");
        String jwt = registration.path("accessToken");
        String[] parts = jwt.split("\\.");

        String alteredPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(jwtPayload(jwt).raw()
                        .replace(jwtPayload(jwt).str("sub"), UUID.randomUUID().toString())
                        .getBytes(StandardCharsets.UTF_8));
        String altered = parts[0] + "." + alteredPayload + "." + parts[2]; // original signature kept

        logout(altered, r)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }

    @Test
    @Tag("AC-14")
    void aCorrectlySignedTokenWithAnotherIssuerIsUnauthenticated() throws Exception {
        String n = freshPhone();
        Response registration = registerUser("Ravi", "Kumar", n);
        registration.then().statusCode(201);
        String r = registration.path("refreshToken");
        Claims real = jwtPayload(registration.path("accessToken").toString());

        String forged = signedToken(JWT_SECRET, "{\"sub\":\"" + real.str("sub") + "\",\"roles\":[\"AUCTIONEER\"],"
                + "\"iss\":\"https://evil.example\",\"iat\":" + (System.currentTimeMillis() / 1000)
                + ",\"exp\":" + (System.currentTimeMillis() / 1000 + 600) + "}");

        logout(forged, r)
                .then()
                .statusCode(401)
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        // the real token of the same session still works
        logout(registration.path("accessToken"), r).then().statusCode(204);
    }

    // ------------------------------------------------------------------ helpers

    private static String realIss(Response registration) {
        return jwtPayload(registration.path("accessToken").toString()).str("iss");
    }

    private static String jsonString(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    /** Builds an HS256 JWT with the given key and payload (already JSON). */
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
