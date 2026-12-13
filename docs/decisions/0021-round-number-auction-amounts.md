# ADR-0021: Auction amounts are round numbers (min bid, bid increment, base price)

- Status: Accepted (EPIC-001 rev3 approved by the user on 2026-12-13, including the detail answers Q2..Q9 as applied and the suggested minBid table as is)
- Date: 2026-12-13
- Deciders: user (product owner), architect

## Context
EPIC-001 rev2 let the auctioneer type any whole number for `minBid` and `bidIncrement`. The limits were percentages of the team budget:
- `minBid` at most 7 % of the budget (FEAT-002 OQ-3)
- `bidIncrement` at least 0.16 % of the budget, rounded up (FEAT-002 FQ-2, FQ-5; this rule was only on the story, never in the feature LLD)

The user objected on 2026-12-13: "my point need not be some percentage value. if a team budget is 10lacks -> minBid 2000; if a team budget is 30lacks -> minBid 5000; if a team budget is 1crore -> minBid 10000. so, our minBid always end with all zeros. so it is easy for everyone who participate in the auction."

The three examples are 0.2 %, 0.17 % and 0.1 % of the budget, so no single ratio or rounding formula produces them. They share one property: each is a round number. Percentage floors also produce non-round minimums, e.g. 0.16 % gives 1,600 / 4,800 / 16,000, and at 1 crore that floor is above the 10,000 minBid.

Options considered:
- **A (chosen):** the auctioneer enters each amount, and the server accepts only round numbers. The app pre-fills a suggested minBid from a table.
- **B (rejected):** the server derives minBid from the budget with a fixed tier table, and minBid leaves the request. Rejected because:
  - it removes the auctioneer's control over local conventions;
  - it needs business values for every budget band, and the user gave only three;
  - it changes the create/edit contract.

The user chose A: "A : looks good, team budget can go as min as 1000". For the detail questions Q2..Q9 the user gave no separate answer, so the architect's recommended answers apply. The user can change them when approving the design.

## Decision
1. **Round number.** One non-zero digit followed only by zeros: `d × 10^n`, `d` in 1..9, `n ≥ 0`.
   - Valid: 1, 5, 20, 500, 1,000, 2,000, 3,000, 10,000, 1,000,000,000.
   - Invalid: 15, 250, 1,500, 2,500, 7,001.
   - Java: `Long.toString(v).matches("[1-9]0*")` in one shared helper, `RoundAmount.isRound(long)` in `common`.
   - SQL: `CHECK (col::text ~ '^[1-9]0*$')`.
   - Violation: 400 `VALIDATION_FAILED` naming the field, with the message "must be a round number such as 1,000, 2,000 or 5,000".
2. **Applies to these stored amounts:**
   - `auction_auction.min_bid`
   - `auction_auction.bid_increment`
   - `player_player.base_price`, for single add and edit (also while LIVE) and for every bulk-upload row
3. **Does not apply to:**
   - `budgetPerTeam`
   - bid amounts during live bidding: a bid is base price + k × increment and can be, for example, 2,500
   - remaining balances
4. **Other limits (rev3):**
   - `1,000 ≤ budgetPerTeam ≤ 1,000,000,000` (the user's new minimum; it was 1)
   - `1 ≤ minBid` and `minBid × 100 ≤ budgetPerTeam × 7`: the 7 % ceiling is kept as a sanity cap
   - `budgetPerTeam ≥ minPlayersPerTeam × minBid` is kept
   - `1 ≤ bidIncrement ≤ budgetPerTeam`; the 0.16 % floor is dropped
   - `1 ≤ basePrice ≤ 1,000,000,000`, still independent of minBid (FEAT-004 OQ-2)
5. **Suggested minBid** (the app pre-fills it, and the auctioneer may change it; the server does not enforce it). Each step is about 3× the previous budget threshold, with minBid in 1-2-5 steps.
   - The rows marked "user" are the user's examples. All other rows are the architect's proposal.
   - Every suggestion meets the 7 % cap (at most 2 % of its band's lowest budget) and the min-players rule even with 30 minimum players (30 × minBid ≤ lowest budget of the band).

   | Team budget (points) | Suggested minBid |
   |---|---|
   | 1,000 – 2,999 | 20 (proposal) |
   | 3,000 – 9,999 | 50 (proposal) |
   | 10,000 – 29,999 | 100 (proposal) |
   | 30,000 – 99,999 | 200 (proposal) |
   | 1,00,000 – 2,99,999 | 500 (proposal) |
   | 3,00,000 – 9,99,999 | 1,000 (proposal) |
   | 10,00,000 – 29,99,999 | 2,000 (user) |
   | 30,00,000 – 99,99,999 | 5,000 (user) |
   | 1,00,00,000 – 2,99,99,999 | 10,000 (user) |
   | 3,00,00,000 – 9,99,99,999 | 20,000 (proposal) |
   | 10,00,00,000 – 29,99,99,999 | 50,000 (proposal) |
   | 30,00,00,000 – 99,99,99,999 | 1,00,000 (proposal) |
   | 1,00,00,00,000 (the maximum) | 2,00,000 (proposal) |

## Consequences
- The rule lives in one helper and in CHECK constraints, so every entry path (auction create/edit, player add/edit, bulk upload) gives the same verdict.
- No auction code exists yet (2026-12-13), so no data migration is needed. The stories FEAT-002, FEAT-004 and FEAT-005 and the FEAT-008 test fixtures change (see the EPIC-001 page, "Rev3 changes per story").
- The LIVE edit lock is unchanged: minBid and the increment are auction settings, locked once LIVE. Base prices of unsold players stay editable while LIVE and are validated the same way.
- Auctioneers can't use common half-steps such as 2,500 or 1,500 as a min bid, increment or base price. If that hurts, widen the rule (e.g. allow `d5 × 10^n`) in one helper and one CHECK.
- The suggestion table is client behaviour. If a second client appears, consider moving it to a small server endpoint.
