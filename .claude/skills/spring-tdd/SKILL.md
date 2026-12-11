---
name: spring-tdd
description: Test-first workflow for CricketAuction developer tests on Spring Boot 4 - Mockito unit tests, @WebMvcTest slices with JWT roles, @JdbcTest repository tests and @SpringBootTest component tests on a real PostgreSQL (Testcontainers). Use when the developer implements a story or fixes a defect. Not for the functional (*FT) tests, which belong to the functional-tester.
metadata:
  origin: Adapted for CricketAuction from ECC springboot-tdd (affaan-m/ECC, MIT)
---

# Spring TDD (CricketAuction developer tests)

Developer tests live in `cricket-auction/src/test/java/com/cricketauction/<module>/...` and run with surefire (`./mvnw -pl cricket-auction test`). The `functional` package is the tester's: never write there.

## Loop

1. Pick one business rule or AC from the Notion story.
2. Write the smallest failing test that expresses it (red). Run it and see it fail for the right reason.
3. Make it pass with the least code (green).
4. Refactor with the tests green. Repeat.
5. Defect fix: first a test that reproduces the defect (from the defect's Steps/Actual), then the fix.

## Which test for what

| What you are testing | Test type | Speed |
|---|---|---|
| Rules in a service (caps, state transitions, validation logic) | Plain JUnit + Mockito | ms |
| HTTP mapping, validation, status codes, `errorCode`, role checks | `@WebMvcTest` slice | ~1 s |
| SQL, constraints, optimistic locking, batch inserts | `@JdbcTest` + Testcontainers | seconds |
| Wiring across layers, migrations, events between modules | `@SpringBootTest` + Testcontainers | slow: few |

## Unit test

```java
@ExtendWith(MockitoExtension.class)
class BidServiceTest {
    @Mock BidRepository repo;
    @InjectMocks BidService service;

    @Test
    void rejectsBidAboveTeamPurse() {
        when(repo.remainingPurse(7L)).thenReturn(1_000L);
        assertThatThrownBy(() -> service.place(new PlaceBid(7L, 42L, 1_500L)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo("BID_ABOVE_PURSE");
    }
}
```

## Web slice with JWT roles

```java
@WebMvcTest(AuctionController.class)
@Import(SecurityConfig.class)
class AuctionControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean AuctionService auctions;      // Boot 4: @MockBean is gone, use @MockitoBean

    @Test
    void createRequiresAuctioneer() throws Exception {
        mvc.perform(post("/api/v1/auctions").contentType(APPLICATION_JSON).content("{\"name\":\"IPL\"}")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_VIEWER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    }

    @Test
    void rejectsBlankName() throws Exception {
        mvc.perform(post("/api/v1/auctions").contentType(APPLICATION_JSON).content("{\"name\":\"\"}")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("name"));
    }
}
```

Assert the RFC 7807 body (`errorCode`, `fieldErrors`), not only the status.

## Repository test on real PostgreSQL

```java
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TestcontainersConfiguration.class, AuctionRepository.class})
class AuctionRepositoryTest {
    @Autowired AuctionRepository repo;

    @Test
    void staleVersionIsRejected() {
        long id = repo.insert("IPL", Instant.parse("2026-12-11T10:00:00Z"));
        repo.updateStatus(id, 0, "LIVE");
        assertThatThrownBy(() -> repo.updateStatus(id, 0, "COMPLETED"))
                .isInstanceOf(OptimisticLockingFailureException.class);
    }
}
```

Flyway runs the real migrations, so the test also proves the migration. Never use H2.

## Component test

Reuse the existing setup (see `ApplicationContextTest`):

```java
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PlayerBulkUploadComponentTest { ... }
```

Keep these few. Each new Spring context costs seconds: share configuration so contexts are cached.

## Conventions

- AssertJ (`assertThat`, `assertThatThrownBy`); `@ParameterizedTest` for boundaries (0, cap, cap+1).
- Fixed `Clock` and fixed `Instant`s; no `Thread.sleep`; tests independent of order.
- Name tests by behaviour: `rejectsBidAboveTeamPurse`, not `testPlace2`.
- Test behaviour, not implementation: don't verify every mock call.
- Before "Dev Done": `./mvnw -pl cricket-auction -am verify` green, including `ModularityTest`.
