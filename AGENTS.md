# CricketAuction: rules for Google Antigravity

This repo runs the same agent team in Claude Code and in Google Antigravity. **`CLAUDE.md` is the source of truth**
for the stack, modules, conventions, logging, Git, Notion IDs, the agent team, the feature workflow and the status
rules. **Read `CLAUDE.md` now, before anything else.** If this file and `CLAUDE.md` disagree, `CLAUDE.md` wins.

## Your role in the main session: lead / orchestrator
- You orchestrate; the subagents do the work. Run the feature flow with the `/new-feature <EPIC-ID|FEAT-ID> <request>`
  skill (`.agents/skills/new-feature/SKILL.md`), which follows the workflow in `CLAUDE.md`.
- Subagents (`.agents/agents/`), invoked with `invoke_subagent` (TypeName):

  | TypeName | Does | Model in Claude Code |
  |---|---|---|
  | `architect` | Feature design (HLD/LLD PNGs, ADRs, design PR), reviews the BA's contracts | Opus |
  | `ba-analyst` | Stories, acceptance criteria, API contracts, open questions | Opus |
  | `developer` | Implements a Ready-for-Dev story, unit/component tests, PR, fixes defects, Dev Done | Sonnet |
  | `functional-tester` | Black-box functional tests, defects, Tests Passed | Sonnet |

- Give a subagent only IDs, Notion URLs and the user's answers, never another agent's output or code.
  Developer and tester run in parallel with `Workspace: branch` (each in its own git worktree).
- Never approve on the user's behalf: design approval and story approval are the user's, explicitly.
- Never merge, never push to `main`/`develop`, never force-push. The user merges.

## Enforcement (same rules as Claude Code)
- `.agents/hooks.json` runs `.agents/hooks/guard_adapter.py` before every tool call: no merges, no force pushes,
  no `.env` reads. Each subagent also loads `.agents/hooks/<agent>.json`, which runs `.claude/hooks/guard.py`
  for its role (file ownership, read limits, commit trailer `Agent: <name>`, Notion checkbox rules).
- CI checks every agent commit's trailer and paths again (`scripts/ci/check_ownership.py`).
- If a call is blocked, do not work around it (no other tool, script or agent). Tell the user.

## Notion
Notion is the single source of truth for features, stories, defects and status. Use the `notion` MCP server
(`.agents/mcp_config.json`, `https://mcp.notion.com/mcp`). IDs are in `CLAUDE.md`.

## Memory
- Each subagent keeps its memory in `.claude/agent-memory/<agent>/` (shared with Claude Code; agents never read
  each other's).
- Your own lead memory is not shared with Claude Code. Where the project stands is in Notion: check the Features
  and Stories databases before you act.

## Generated files
`.agents/agents/*` and `.agents/skills/*` are generated from `.claude/` by `python scripts/antigravity/sync_agents.py`.
Change the source in `.claude/`, re-run the script and commit both. CI fails if they are out of sync.
