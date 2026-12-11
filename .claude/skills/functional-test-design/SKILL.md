---
name: functional-test-design
description: Black-box functional test design for CricketAuction - turning a Notion story's acceptance criteria and API contract into RestAssured *FT tests (positive, negative, boundary, auth/role, concurrency, idempotency, problem-details checks), test data isolation, and writing precise defects. Use when the functional-tester writes or reviews functional tests or logs a defect.
---

# Functional test design (CricketAuction)

You test the running app over HTTP only, from the story's **Acceptance Criteria** and **API Contract** (and the feature's sequence diagram, if the story links one). You never look at application code.

## 1. From AC to test cases

For every AC, write at least the case the AC states. Then add the cases the contract implies:

| Dimension | Ask | Example |
|---|---|---|
| Happy path | Does the stated outcome happen, with the contract's status and body? | `201`, `Location` header, body fields |
| Validation | Each required field missing / blank / too long / wrong type | `400 VALIDATION_FAILED`, `fieldErrors[].field` |
| Boundaries | min, max, max+1, zero, negative | bid = purse, purse+1 |
| Business rules | each BR-n violated once | `409 AUCTION_NOT_LIVE` |
| Auth | no token, expired/invalid token, wrong role, other user's data | `401 UNAUTHENTICATED`, `403 FORBIDDEN` |
| Not found | unknown id | `404 <X>_NOT_FOUND` |
| Concurrency | two updates with the same `version` | second gets `409 CONCURRENT_UPDATE` |
| Idempotency | repeat the same request | as the contract says |
| Observability | `X-Request-Id` echoed; `requestId` in problem details | |

Only assert what the story or contract promises. If a case matters but the story is silent, **don't invent the expected result**: raise it to the lead as a question for the BA.

## 2. Test shape

```java
@Tag("FEAT-002")
class FEAT002AuctionCreateFT extends FunctionalTestBase {

    @Test @Tag("AC-1")
    void auctioneerCreatesAuction() {
        given().auth().oauth2(tokenFor("auctioneer-1", "AUCTIONEER"))
            .contentType(JSON).body(Map.of("name", unique("IPL")))
        .when().post("/api/v1/auctions")
        .then().statusCode(201)
            .header("Location", matchesPattern(".*/api/v1/auctions/\\d+"))
            .body("status", equalTo("DRAFT"));
    }

    @Test @Tag("AC-2")
    void blankNameIsRejected() {
        given().auth().oauth2(tokenFor("auctioneer-1", "AUCTIONEER"))
            .contentType(JSON).body(Map.of("name", ""))
        .when().post("/api/v1/auctions")
        .then().statusCode(400)
            .contentType("application/problem+json")
            .body("errorCode", equalTo("VALIDATION_FAILED"))
            .body("fieldErrors.field", hasItem("name"));
    }
}
```

- One behaviour per test; name it as the behaviour (`blankNameIsRejected`).
- Tag every test with the story and AC. One AC may have several tests.
- Shared helpers (token minting, unique names, data builders) live in the `functional` package; never import application classes.
- Tokens: until a login story exists, sign an HS256 JWT with the base class's test secret, putting the role in the `roles` claim. After that, prefer the real login endpoint.

## 3. Test data

- Tests share one database per run: make data unique (`unique("IPL")` adds a random suffix), never depend on order or on another test's data.
- Build preconditions through the API (create the auction, then the team...), not by SQL. If a precondition cannot be reached through the API, ask the lead.
- Spreadsheet/photo fixtures go in `src/test/resources/functional/`.

## 4. Running

```bash
./mvnw -B -pl cricket-auction verify -DskipUnitTests -Dit.test='FEAT002*'
```

Reports: `cricket-auction/target/failsafe-reports/`. A failing test first gets re-run once: if it is flaky, fix the test (data isolation, timing), don't log a defect.

## 5. Writing a defect (Defects database)

- **Title**: what is wrong, in one line (`POST /auctions accepts a 101-char name`).
- **Story** relation, **AC Ref** (`AC-2`), **Severity** (Critical: data loss/security; Major: AC fails; Minor: wrong message/code detail).
- **Steps**: the exact request (method, path, headers without the token value, body).
- **Expected**: quoted from the AC or contract.
- **Actual**: status, body, `requestId` (lets the developer find the `final_log`).
- One defect per distinct problem. Never weaken or delete a test to get green; a disputed expectation goes to the BA.
