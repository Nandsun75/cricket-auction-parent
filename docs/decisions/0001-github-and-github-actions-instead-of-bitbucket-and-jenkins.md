# ADR-0001: GitHub and GitHub Actions instead of Bitbucket and Jenkins

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The brief assumed Bitbucket and a later Jenkins. The user wants to showcase the project and avoid hosting a CI server.

## Decision
Host the code on GitHub (`Nandsun75/cricket-auction-parent`, private for now). CI is GitHub Actions (`.github/workflows/ci.yml`: guardrail checks, `./mvnw verify` with Testcontainers). Agents use the official `gh` CLI for PRs, so no custom `scripts/bitbucket/` REST helpers and no `Jenkinsfile`.

## Consequences
No CI server to run. Private repos get a monthly quota of free Actions minutes; making the repo public later removes the limit and enables the showcase. Secrets never go in the repo (`.env.example` only; Actions secrets for CI). `gh` needs the `repo` and `workflow` token scopes.
