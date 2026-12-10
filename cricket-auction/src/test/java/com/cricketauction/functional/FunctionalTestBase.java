package com.cricketauction.functional;

import com.cricketauction.CricketAuctionApplication;
import io.restassured.RestAssured;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base for functional tests (owned by the functional-tester agent).
 * <p>
 * Starts the whole application on a random port with a real PostgreSQL (Testcontainers) and points
 * RestAssured at it, so tests call the real controllers over HTTP exactly like a client would.
 * Tests are written from the Notion story's acceptance criteria and API contract only: never import or
 * call application classes other than {@link CricketAuctionApplication}.
 * <p>
 * Conventions: class {@code FEATnnn<Name>FT}, one or more tests per AC, tagged
 * {@code @Tag("FEAT-002") @Tag("AC-3")}. Run: {@code ./mvnw -pl cricket-auction verify -DskipUnitTests}.
 */
@SpringBootTest(classes = CricketAuctionApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class FunctionalTestBase {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    private static final String JWT_SECRET = randomSecret();

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    protected int port;

    @DynamicPropertySource
    static void appProperties(DynamicPropertyRegistry registry) {
        registry.add("app.security.jwt.secret", () -> JWT_SECRET);
    }

    @BeforeEach
    void pointRestAssuredAtTheApp() {
        RestAssured.baseURI = "http://localhost";
        RestAssured.port = port;
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    private static String randomSecret() {
        byte[] key = new byte[48];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }
}
