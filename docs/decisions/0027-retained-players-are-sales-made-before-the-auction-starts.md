# ADR-0027: Retained players are sales made before the auction starts

- Status: Proposed (EPIC-004, awaiting the user's approval)
- Date: 2026-12-18
- Deciders: user (product owner), architect

## Context
The user wants each team to keep up to N players before the live auction (retentions, captain and vice-captain included).
N is an optional auction setting chosen by the auctioneer. The auctioneer adds those players to the auction like any other
player, then assigns each to a team at a price they choose, and the price comes off that team's purse.
Today a sale happens only in a live lot with at least one bid (FEAT-023 `NO_BIDS`), and the player card and results assume that.

Options considered:
- (a) **A retained player is a SOLD player with `retained = true`, written in DRAFT through the team purse. Chosen.**
  Squads, purse, results and the start check already work from SOLD players and the purse, so they need small changes only.
- (b) A separate retention table outside the player's status. Every squad, purse and results query would need a union. Rejected.
- (c) Retain during LIVE through a zero-bid lot. Mixes two flows in bidding and the live state. Rejected; DRAFT only.

## Decision
1. `auction_auction.max_retained_per_team integer NULL CHECK (1..30)`; `NULL` means retentions are off. Must be ≤ `max_players_per_team`.
2. `player_player.retained boolean NOT NULL DEFAULT false` and `captaincy text NULL CHECK (captaincy IN ('CAPTAIN','VICE_CAPTAIN'))`,
   with `CHECK (captaincy IS NULL OR retained)` and `CHECK (NOT retained OR status = 'SOLD')`. Partial unique indexes give one
   captain and one vice-captain per team: `(auction_id, sold_team_id, captaincy) WHERE captaincy IS NOT NULL`.
3. Retain, change and release run only in `DRAFT`, under the auction guard row lock (ADR-0015, new `ChangeScope.RETENTIONS`),
   in one transaction with `TeamPurses.recordPurchase` / a new `TeamPurses.refundPurchase`. Price: round amount (ADR-0021) from
   `minBid` to the team's remaining purse, and the team must still afford its remaining minimum squad at `minBid` each.
4. Start check (FEAT-008): players needed `R` drops by the number of retained players; `P` already counts only players not SOLD.
5. Results (FEAT-015), squads and the player card (FEAT-020) show `retained` and `captaincy`; a retained card has no bids.
   Retained players are left out of the MVP.

## Consequences
- Easier: no new table; purse, squad size and the live `maxBid` stay correct because the debit goes through the purse.
- Harder: auction edits must not drop `budgetPerTeam` below a team's spend or `maxPlayersPerTeam` / `maxRetainedPerTeam` below a
  team's retained count (409). A retained player cannot be deleted or have its team deleted until released.
- Amends ADR-0021 (a sale without bids) and ADR-0022 (sales outside a lot, before the live state exists).
