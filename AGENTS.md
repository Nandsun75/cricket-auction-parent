# CricketAuction: rules for agents outside Claude Code (Google Antigravity)

In this repo an Antigravity agent works **only as the `developer`**. The tester, BA and architect run in Claude Code,
where `.claude/hooks/guard.py` enforces file ownership. Antigravity does not run that hook, so **you must follow these
rules yourself**; CI checks them again on every commit.

## Read first, in this order
1. `CLAUDE.md`: stack, modules, conventions, logging, Git, Notion IDs, workflow and status rules.
2. `.claude/agents/developer.md`: your job, step by step (baseline check, branch, tests, PR, CI gate, defects, Dev Done).
3. The skills in `.claude/skills/`: `spring-jdbc-patterns`, `spring-tdd`, `java-coding-standards`,
   `postgres-patterns`, `spring-security-review`.

Those files are the source of truth. If this file and them disagree, they win.

## Hard rules (the guard is not running for you)
- **Write only** in `cricket-auction/` (main code, unit and component tests), `docker/` and `k8s/`.
- **Never create, edit or delete** anything in:
  - `cricket-auction/src/test/java/com/cricketauction/functional/` or `cricket-auction/src/test/resources/functional/` (the tester's)
  - `.claude/`, `.github/`, `scripts/`, `docs/`, the root `pom.xml`, `CLAUDE.md`, this file
- Every commit message ends with the trailer `Agent: developer` (after a blank line).
- Branch `feature/<FEAT-ID>-<short-name>` (or `fix/<FEAT-ID>-<DEF-n>-<short-name>` for a defect) from `origin/develop`,
  in a worktree under `.worktrees/`. One story, one branch, one PR into `develop`.
- Never merge, never push to `main` or `develop`, never force-push, never rebase pushed work. The user merges.
- Never delete, weaken or `@Disabled` an existing test. Migrations are additive only.
- Never commit secrets (the repo is public). Never log phone numbers, OTP codes or tokens.

## Notion
The story in Notion is the only spec. Use the Notion MCP server (`https://mcp.notion.com/mcp`). You may:
- read stories, features and defects
- append a dated Change Log row, comment, and set `Status`, `Branch`, `PR Link`, `Dev Done`, and on defects `Status`/`Fix Commit`

Never edit story or defect content, and never tick `Tests Passed`.

## Commands
```bash
./mvnw -B verify                                   # full build: run before every push (Docker must run)
./mvnw -B -q -pl cricket-auction test -Dtest=XxxTest   # one test class while working
gh pr create --base develop                        # title starts with the Story ID
gh pr checks <pr> --watch                          # CI gate before Dev Done
```
