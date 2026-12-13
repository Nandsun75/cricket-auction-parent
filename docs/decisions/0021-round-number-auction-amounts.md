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
- **A (chosen):** the auctioneer enters each amount, and the server accepts only round numbers. The app pre-fills a suggested minBid from a table (removed by the amendment of 2026-12-13 below).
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
   - ~~`1 ≤ basePrice ≤ 1,000,000,000`, still independent of minBid (FEAT-004 OQ-2)~~ replaced 2026-12-13: basePrice is optional and, when set, `minBid ≤ basePrice ≤ budgetPerTeam` (see the amendment below)
5. ~~**Suggested minBid** table~~ removed 2026-12-13 (see the amendment below). The user's budget → amount table was meant as bid slabs, not as a min bid suggestion.

## Consequences
- The rule lives in one helper and in CHECK constraints, so every entry path (auction create/edit, player add/edit, bulk upload) gives the same verdict.
- No auction code exists yet (2026-12-13), so no data migration is needed. The stories FEAT-002, FEAT-004 and FEAT-005 and the FEAT-008 test fixtures change (see the EPIC-001 page, "Rev3 changes per story").
- The LIVE edit lock is unchanged: minBid and the increment are auction settings, locked once LIVE. Base prices of unsold players stay editable while LIVE and are validated the same way.
- Auctioneers can't use common half-steps such as 2,500 or 1,500 as a min bid, increment or base price. If that hurts, widen the rule (e.g. allow `d5 × 10^n`) in one helper and one CHECK.
- ~~The suggestion table is client behaviour.~~ The suggestion table was removed on 2026-12-13.

## Amendment 2026-12-13 (EPIC-001 rev5, user)
The user clarified the meaning of minBid and replaced the suggestion table (accepted "I am ok for 1 - 8" on 2026-12-13):

1. **minBid is the minimum base price** of the auction: the lowest price any player can be sold for. The round rule, the 7 % cap and `budgetPerTeam ≥ minPlayersPerTeam × minBid` stay.
2. **Player base price is optional.** When it is set, it is round and `minBid ≤ basePrice ≤ budgetPerTeam`. Without one, bidding on the player opens at minBid. A DRAFT edit that raises minBid above, or lowers the budget below, an existing player's base price is refused with 409 `PLAYER_PRICES_OUT_OF_RANGE`.
3. **The suggested-minBid table is dropped.** The user's table (10 lakh → 2,000, 30 lakh → 5,000, 1 crore → 10,000) was meant as bid slabs.
4. **Bid slabs.** `bidIncrement` is the default raise. An optional list of up to 10 slabs per auction (`fromAmount → increment`, both round, `minBid < fromAmount < budgetPerTeam`, increments growing with `fromAmount`) overrides it: the raise after a current bid is the increment of the slab with the largest `fromAmount ≤ currentBid`, else `bidIncrement`. Slabs are stored in `auction_bid_slab`, sent as the whole list in the auction create/edit body, and locked once LIVE like the other settings.
5. **One pure function** in the auction module's public API, `BidRules` (`openingBid(basePrice)`, `currentRaise(currentPrice)`, `nextBid(currentPrice)`), is the only place live bidding (FEAT-006/007) gets its amounts from. Bidding model (user, 2026-12-13): the app shows the current price, the current raise and the leading team; the auctioneer taps a team to record its bid at current price + current raise (the first tap on a player records the opening price).
6. Bids stay unrestricted by the round rule: a slab threshold does not snap the bid (e.g. 98,000 → 1,03,000 → 1,13,000 with a 1,00,000 → 10,000 slab).

Rejected: a separate `PUT /auctions/{id}/bid-slabs` endpoint (a second version and lock path, and the cross-field checks against minBid and budget would be split over two requests); auto-raising or clearing player base prices when minBid changes (silent data changes).

## Amendment 2026-12-13 (EPIC-001 rev6, Proposed; user decision)
- **Owners bid from their own phones with three options** (replaces "no jump bids", E1-Q51 and point 5 above): with N = the next valid amount (the opening price before the first bid, else current + raise) and the raise from the slabs for the current price, the options are N, N + raise and N + 3 × raise, i.e. current + 1, 2 and 4 raises. A bid by the leading team is still ignored (200).
- `BidRules` gets `bidOptions(currentPriceOrNull, openingPrice)` and `maxBid(remaining, squadSize)` = 0 when `squadSize ≥ maxPlayersPerTeam`, else `remaining − minBid × max(0, minPlayersPerTeam − squadSize − 1)`; it therefore also carries the min/max players per team. It stays the only place amounts are computed. Bids stay unrestricted by the round rule.
