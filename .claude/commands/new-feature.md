---
description: Run the CricketAuction feature workflow for a story (BA → approval → Dev + Test in parallel → defect loop → Completed)
argument-hint: <FEAT-ID> [feature request text]
---
You are the lead/orchestrator. Story: **$1**. Extra request text from the user: $ARGUMENTS

Follow the workflow in `CLAUDE.md` exactly:

1. **Analysis.** Find the story $1 in the Notion Stories database (create it in `Backlog` if missing). Delegate to the `ba-analyst` subagent with the story ID, the Notion page URL and the user's request. When it returns, show the user the summary and any open questions, ask them, and pass answers back to `ba-analyst` until the story is `Awaiting Approval`.
2. **Approval gate.** Ask the user to review the story in Notion and approve it. Do not continue without an explicit approval. Then tell `ba-analyst` the user approved, so it sets `Ready for Dev`.
3. **Build and test in parallel.** Start the `developer` and `functional-tester` subagents in the same turn, each with only the story ID and Notion URL (they read the story themselves). Do not pass one agent's output or code to the other.
4. **Defect loop.** Relay only through Notion: when the tester reports defects, start `developer` with the defect IDs; when the developer reports fixes, start `functional-tester` to verify. Send `Disputed` defects to `ba-analyst`. Repeat until no defect is `Open` or `Fixed`.
5. **Finish.** Confirm in Notion that `Dev Done` and `Tests Passed` are ticked, the PR exists and the story is `Completed`. Give the user the PR link to review and merge. Never merge it yourself.
