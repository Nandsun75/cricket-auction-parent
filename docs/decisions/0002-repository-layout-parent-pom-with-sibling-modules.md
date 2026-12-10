# ADR-0002: Repository layout: parent POM with sibling modules

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The app starts as a modular monolith but may be split into microservices. Testing must be independent of the application code.

## Decision
The git root holds a Maven parent POM (`cricket-auction-parent`). The monolith is the module `cricket-auction/`. Each service keeps its own functional tests in `src/test/java/com/cricketauction/functional` (user decision 2026-12-10, replacing separate `integration-tests/` and `functional-tests/` modules). Future services become new sibling modules with the same layout.

## Consequences
Splitting a module out later is a move, not a restructure, and its functional tests move with it. The tester's black-box rule is enforced by path inside the module (ADR-0009). Functional tests run in the same JVM as the app, so they could technically call application classes; the hook stops the tester from reading them and review catches imports.
