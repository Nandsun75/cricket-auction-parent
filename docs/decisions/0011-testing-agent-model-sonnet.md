# ADR-0011: Testing agent model: Sonnet

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
Step 0 question 4.

## Decision
`functional-tester` runs on `sonnet` (user decision). `developer` also on `sonnet`, `ba-analyst` on `opus` (brief defaults).

## Consequences
Can be changed per agent in `.claude/agents/*.md` frontmatter.
