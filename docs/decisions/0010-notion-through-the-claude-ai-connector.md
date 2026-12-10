# ADR-0010: Notion through the claude.ai connector

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The brief asked for the Notion MCP server in a committed `.mcp.json`. The user already connected Notion as a claude.ai connector.

## Decision
Agents use the connector's tools (`mcp__claude_ai_Notion__*`); no `.mcp.json`. The board lives on a private top-level page "CricketAuction" (no parent page was given; it can be moved).

## Consequences
Works wherever the user is signed in to Claude with the connector; a teammate would need their own connector or a `.mcp.json` later.
