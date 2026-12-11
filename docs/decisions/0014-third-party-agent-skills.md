# ADR-0014: Third-party agent skills and plugins

- Status: Accepted
- Date: 2026-12-11
- Deciders: user (product owner), lead

## Context
The user wants community skills to help the architect, developer and tester. Plugins can add skills, agents, slash commands and hooks. Hooks run on every tool call or session in every agent, next to our guardrail hook. Every installed skill adds its description to every agent's context, and too many overlapping skills make agents pick the wrong one. Candidates reviewed on 2026-12-11: diagram-design, andrej-karpathy-skills, mattpocock/skills, addyosmani/agent-skills, ECC, ponytail, gstack, caveman, BMAD-METHOD, get-shit-done, and a repository named claude-men.

## Decision
- Installed as project-scope plugins (`.claude/settings.json`): `diagram-design`, `andrej-karpathy-skills`, `mattpocock-skills`, `agent-skills` (Addy Osmani). None of them registers hooks.
- ECC is not installed: it has 328 skills, 72 agents and about 30 hooks, and its Spring skills teach JPA. Five of its skills were rewritten for this project in `.claude/skills/`: `spring-jdbc-patterns`, `spring-tdd`, `spring-security-review`, `java-coding-standards`, `postgres-patterns` (MIT, notice in `.claude/skills/THIRD_PARTY_NOTICES.md`). A project skill `functional-test-design` was added for the black-box tester.
- Not installed:
  - ponytail and caveman: their hooks inject behaviour into every session and subagent.
  - BMAD-METHOD and get-shit-done: each brings a competing workflow and source of truth (`_bmad/`, `.planning/`).
  - gstack: needs a global install with Bun and compiled binaries, is browser- and iOS-oriented, and its ship/deploy skills push and open PRs.
  - claude-men: an unofficial, non-fork copy of claude-mem that promotes a crypto token. A shared cross-session memory would also break the tester's black-box isolation.
- Each agent preloads a few skills (`skills:` in its frontmatter) and loads others on demand with the Skill tool. Project rules (`CLAUDE.md`, ADRs, agent files) always win over a skill.
- Adding a plugin needs a lead review first: check for hooks, MCP servers, agents, size and overlap. Then record it here or in a new ADR.

## Consequences
- Agents get focused guidance on our stack without hooks that could conflict with `guard.py`.
- The adapted skills are ours to maintain. The plugins update from their marketplaces, which are listed in `extraKnownMarketplaces` so every machine and worktree resolves them.
- Some plugin skills assume GitHub issues or a different workflow (e.g. `mattpocock-skills:to-tickets`, `triage`). Agents are told that Notion and our workflow take precedence.
