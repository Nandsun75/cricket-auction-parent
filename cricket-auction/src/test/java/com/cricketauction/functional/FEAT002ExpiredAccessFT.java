package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.deleteAuction;
import static com.cricketauction.functional.AuctionTestHelper.editBody;
import static com.cricketauction.functional.AuctionTestHelper.getAuction;
import static com.cricketauction.functional.AuctionTestHelper.listAuctions;
import static com.cricketauction.functional.AuctionTestHelper.postAuction;
import static com.cricketauction.functional.AuctionTestHelper.putAuction;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-002 AC-20, BR-2 & BR-3: an expired access token returns 401 UNAUTHENTICATED on every
 * auction endpoint, including the public GET /api/v1/auctions/{id}.
 */
@Tag("FEAT-002")
class FEAT002ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "2s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-20")
    @Tag("AC-25")
    @Tag("AC-30")
    void expiredAccessTokenIsRejectedWith401OnPublicGetAndAllProtectedEndpoints() {
        Response registration = registerUser("Ravi", "Kumar", freshPhone());
        registration.then().statusCode(201).body("expiresIn", equalTo(2));
        String token = registration.path("accessToken");

        Map<String, Object> body = validCreateBody();
        String id = createAuctionId(token, body);

        // Deterministically expired 3 s after issue when ttl = 2 s and clock-skew = 0 s
        sleepMillis(3000);

        // Public GET must still reject an expired token with 401 (BR-2)
        getAuction(token, id)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue());

        // Public GET without token still works
        getAuction(id).then().statusCode(200).body("canManage", equalTo(false));

        // Protected endpoints all return 401 UNAUTHENTICATED
        postAuction(token, body)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        listAuctions(token)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        putAuction(token, id, editBody(body, 0))
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));

        deleteAuction(token, id)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"));
    }
}
