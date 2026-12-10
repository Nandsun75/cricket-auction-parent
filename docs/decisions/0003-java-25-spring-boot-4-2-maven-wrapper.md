# ADR-0003: Java 25, Spring Boot 4.2, Maven wrapper

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The brief asks for the current LTS Java and latest stable Spring Boot, with Maven by default (user confirmed Maven).

## Decision
Java 25 (Temurin), Spring Boot 4.2.0, Spring Modulith 2.2.0, Maven 3.10.2 via the wrapper (`./mvnw`). Versions checked on Maven Central / start.spring.io on 2026-12-10.

## Consequences
Boot 4 uses Jackson 3 (`tools.jackson`) and modular starters (e.g. `spring-boot-starter-webmvc`, `-flyway`); examples written for Boot 3 need adapting. RestAssured 7 needs an explicit JSON path engine (`json-path-jayway`).
