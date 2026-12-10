package com.cricketauction.ft;

import io.restassured.RestAssured;
import org.junit.jupiter.api.BeforeAll;

/**
 * Base for black-box functional tests against a running environment (docker compose locally,
 * the dev cluster later). Set the target with -Dfunctional.baseUrl=...
 * <p>
 * Conventions: one or more tests per acceptance criterion, tagged with the story and AC,
 * e.g. {@code @Tag("FEAT-002") @Tag("AC-3")}, in a class named after the story ({@code FEAT002AuctionCrudFT}).
 */
public abstract class FunctionalTestBase {

    @BeforeAll
    static void configureRestAssured() {
        RestAssured.baseURI = System.getProperty("functional.baseUrl", "http://localhost:8080");
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }
}
