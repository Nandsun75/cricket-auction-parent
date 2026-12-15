package com.cricketauction.functional;

import static com.cricketauction.functional.AuctionTestHelper.createAuctionId;
import static com.cricketauction.functional.AuctionTestHelper.validCreateBody;
import static com.cricketauction.functional.BulkUploadTestHelper.getJob;
import static com.cricketauction.functional.BulkUploadTestHelper.jobPath;
import static com.cricketauction.functional.BulkUploadTestHelper.submit;
import static com.cricketauction.functional.BulkUploadTestHelper.upload;
import static com.cricketauction.functional.BulkUploadTestHelper.uploadWithoutToken;
import static com.cricketauction.functional.BulkUploadTestHelper.validFile;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.response.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FEAT-005 AC-16 and BR-1: no token, a malformed token ({@code Bearer abc.def.ghi}) or an expired token → 401
 * UNAUTHENTICATED on both the upload and the job read. Access tokens live 5 s here (as in FEAT004ExpiredAccessFT).
 */
@Tag("FEAT-005")
class FEAT005ExpiredAccessFT extends FunctionalTestBase {

    @DynamicPropertySource
    static void shortAccessToken(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.ttl", () -> "5s");
        registry.add("app.security.jwt.clock-skew", () -> "0s");
    }

    @Test
    @Tag("AC-16")
    void missingMalformedAndExpiredTokensAreUnauthenticatedOnBothEndpoints() {
        Response registration = registerUser("Ravi", "Owner", freshPhone());
        registration.then().statusCode(201);
        String token = registration.path("accessToken");
        String auctionId = createAuctionId(token, validCreateBody());
        long jobId = submit(token, auctionId, validFile(1));

        // No token
        assertUnauthenticated(uploadWithoutToken(auctionId, validFile(1)));
        assertUnauthenticated(given().get(jobPath(auctionId, jobId)));

        // Malformed token
        assertUnauthenticated(upload("abc.def.ghi", auctionId, validFile(1)));
        assertUnauthenticated(getJob("abc.def.ghi", auctionId, jobId));

        // Expired token: 6 s after issue with ttl = 5 s and clock-skew = 0 s
        sleepMillis(6_000);
        assertUnauthenticated(upload(token, auctionId, validFile(1)));
        assertUnauthenticated(getJob(token, auctionId, jobId));
    }

    private static void assertUnauthenticated(Response response) {
        response.then()
                .statusCode(401)
                .contentType("application/problem+json")
                .body("errorCode", equalTo("UNAUTHENTICATED"))
                .body("requestId", notNullValue())
                .body("jobId", nullValue());
    }
}
