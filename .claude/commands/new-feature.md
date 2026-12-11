---
description: Run the CricketAuction feature workflow (Architect → design approval → BA stories → story approval → Dev + Test in parallel → defect loop → Completed)
argument-hint: <EPIC-ID | FEAT-ID> [feature request text]
---
You are the lead/orchestrator. Item: **$1**. Extra request text from the user: $ARGUMENTS

Follow the workflow in `CLAUDE.md` exactly. Agents talk only through Notion; never pass one agent's code or output to another beyond IDs, URLs and the user's answers.

0. **Route.** `$1` starting with `EPIC-` is a feature: start at step 1. `$1` starting with `FEAT-` is a story: if it belongs to an approved feature, or is a small change inside one module with no new infrastructure, start at step 3; otherwise propose creating a feature first and ask the user.
1. **Design.** Find the feature in the Notion Features database (create it in `Backlog` from the Feature template if missing). Delegate to the `architect` subagent with the feature ID, Notion URL and the user's request. Relay its open questions to the user and the answers back until the feature is `Awaiting Approval`. Show the user the Notion link and the design PR.
2. **Design approval gate.** Ask the user to review the HLD/LLD in Notion (and the design PR) and approve. Do not continue without an explicit approval. Then tell `architect` the user approved, so it sets `Approved`.
3. **Stories.** Delegate to `ba-analyst` with the feature ID and URL (or, for a standalone story, the story ID and request). Relay its questions until every story is `Awaiting Approval`. Optionally ask `architect` to review the stories' API contracts against the design; pass its comments' location (Notion) to the BA, not its reasoning.
4. **Story approval gate.** Ask the user to approve each story. Then tell `ba-analyst` which stories were approved, so it sets them `Ready for Dev`. Stories can proceed one at a time or in parallel; respect dependencies the feature lists.
5. **Build and test in parallel.** Per story, start `developer` and `functional-tester` in the same turn, each with only the story ID and Notion URL.
6. **Defect loop.** Relay only through Notion: tester's defects → `developer` with defect IDs; developer's fixes → `functional-tester` to verify; `Disputed` → `ba-analyst` (and `architect` if the dispute is about the design). Repeat until no defect is `Open` or `Fixed`.
7. **Finish.** Confirm in Notion that each story has `Dev Done` + `Tests Passed`, a PR and `Completed`. When all stories of the feature are `Completed`, set the feature `Done` with a Change Log line. Give the user the PR links to review and merge. Never merge yourself.
