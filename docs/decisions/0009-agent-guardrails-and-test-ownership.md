# ADR-0009: Agent guardrails and test ownership

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The user requires: the tester never touches the code base, the developer never touches functional or integration tests, and every agent has independent memory and context.

## Decision
Ownership lives in `.claude/hooks/ownership.json`. A PreToolUse hook (`.claude/hooks/guard.py`) uses the hook's `agent_type` to block reads/writes outside each agent's area, shell commands that read or write forbidden paths, merges/force-pushes, commits without the `Agent:` trailer or with foreign staged files, and Notion edits such as the developer ticking `Tests Passed`. CI re-checks every agent commit (`scripts/ci/check_ownership.py`) and runs the hook's self-test. Agents have `memory: project` (separate folders) and cannot read each other's memory. Functional tests (the tester's; the whole app on a random port with real PostgreSQL, called over HTTP) live in the tester-owned package `cricket-auction/src/test/java/com/cricketauction/functional/`; inside `cricket-auction/` the tester may read only that package, its resources and the failsafe reports, and the developer may write everything except it.

## Consequences
Shell-command checks are heuristics; CI is the backstop. Developers still write unit and Spring component tests in `cricket-auction/src/test`. The hook fails closed for subagents. Changing a rule = editing `ownership.json` (lead only).
