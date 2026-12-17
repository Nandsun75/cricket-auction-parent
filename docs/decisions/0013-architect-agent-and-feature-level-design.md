# ADR-0013: Architect agent and feature-level design (HLD/LLD as PNGs in Notion)

- Status: Accepted
- Date: 2026-12-11
- Deciders: user (product owner), lead

## Context
Until now the BA wrote each story including a Mermaid LLD. Features that span several modules need a design step above the story: which modules take part, which events flow between them, who owns which data. The user wants HLDs as architecture diagrams and LLDs as sequence diagrams, made with the `diagram-design` skill, and attached to Notion as PNGs. Options considered: (a) one combined architect+BA agent; (b) a separate architect working per feature, with the BA per story. A combined agent has fewer handoffs, but it mixes design decisions with requirement wording and gives the user no separate design approval.

## Decision
Option (b).
- New `architect` agent (opus, own memory). It owns `docs/` (ADRs, `architecture.md`, `docs/design/<EPIC-ID>/`) and the Notion **Features** database (EPIC-nnn). For each feature it writes the scope, the HLD (architecture diagram), one sequence diagram per main flow (LLD), the non-functional notes and a proposed story breakdown. Diagram sources are `diagram-design` HTML files in `docs/design/<EPIC-ID>/`; the exported PNGs are attached to the feature page. Design changes go through a PR from `design/<EPIC-ID>-...` into `develop`.
- Flow: architect → feature `Awaiting Approval` → **user approves the design** → `Approved` → BA breaks it into stories linked to the feature (relation `Feature`) → user approves each story → developer + tester as before. A feature is `Done` when all its stories are `Completed`.
- The BA keeps owning stories: business rules, ACs, API contract. Stories reference the feature's sequence diagrams instead of redrawing them; the architect reviews the contracts against the design and comments, never edits.
- Small changes inside one module that need no new infrastructure may skip the architect: the BA writes the story directly.
- Guardrails: `architect` may write only `docs/` and its memory, may not tick `Dev Done` / `Tests Passed` or change Notion schemas (ownership.json, guard.py, CI ownership check).

## Consequences
- Design is approved once per feature, before stories exist; stories get shorter and consistent across a feature.
- One more handoff and one more PR per feature. The `docs/design` HTML is the editable source; the PNG in Notion is a copy that must be re-exported and re-attached when the design changes.
- PNG export needs Python Playwright on the machine that runs the architect.
- The Story template's Mermaid LLD section is replaced by a "Design" section that links the feature.
