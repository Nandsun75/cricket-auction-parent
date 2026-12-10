# ADR-0002: Repository layout: parent POM with sibling modules

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The app starts as a modular monolith but may be split into microservices. Testing must be independent of the application code.

## Decision
The git root holds a Maven parent POM (`cricket-auction-parent`). The monolith is the module `cricket-auction/`. Black-box tests are separate modules: `integration-tests/` and `functional-tests/`. Future services become new sibling modules.

## Consequences
Splitting a module out later is a move, not a restructure. Test modules have no compile dependency on the app, which makes the tester's black-box rule enforceable by path.
