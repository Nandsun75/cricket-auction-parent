# EPIC-003: every backend endpoint mapped to an Android screen

Source: `develop` at `5089a81`, 42 endpoints in 8 controllers. Phase A uses all 42; no endpoint is left to the web app only. Phase B adds 3 (ADR-0025).

| # | Endpoint | Who | Android screen (feature module) | LLD flow |
|---|----------|-----|---------------------------------|----------|
| 1 | POST /api/v1/auth/register | anyone | Register (login) | seq-app-session |
| 2 | POST /api/v1/auth/register/verify | anyone | Register: OTP (login) | seq-app-session |
| 3 | POST /api/v1/auth/login | anyone | Login (login) | seq-app-session |
| 4 | POST /api/v1/auth/login/verify | anyone | Login: OTP (login) | seq-app-session |
| 5 | POST /api/v1/auth/refresh | signed in | none: core/auth refresh | seq-app-session |
| 6 | POST /api/v1/auth/logout | signed in | Profile: Sign out (settings) | seq-app-session |
| 7 | GET /api/v1/users/lookup | auctioneer | Team form, Player form: owner or player name check (teams, players) | seq-teams-owners |
| 8 | POST /api/v1/auctions | auctioneer | New auction (setup) | seq-auction-setup |
| 9 | GET /api/v1/auctions | signed in | My auctions, tabs by role (auctions) | seq-auction-setup, seq-teams-owners |
| 10 | GET /api/v1/auctions/{id} | public | Auction details, setup checklist (auctions, setup) | seq-auction-setup |
| 11 | PUT /api/v1/auctions/{id} | owner | Edit auction (setup) | seq-auction-setup |
| 12 | DELETE /api/v1/auctions/{id} | owner | Edit auction: Delete (setup) | seq-auction-setup |
| 13 | POST /api/v1/auctions/{id}/start | owner | Setup checklist: Start (setup) | seq-start-lots-complete |
| 14 | POST /api/v1/auctions/{id}/complete | owner | Live room: Complete auction (live) | seq-start-lots-complete |
| 15 | POST /api/v1/auctions/{id}/teams | owner | Add team (teams) | seq-teams-owners |
| 16 | GET /api/v1/auctions/{id}/teams | public | Teams list, purses in live room and results (teams, live, results) | seq-teams-owners, seq-results |
| 17 | GET /api/v1/auctions/{id}/teams/{teamId} | public | Team details, invitation (teams, invite) | seq-teams-owners |
| 18 | PUT /api/v1/auctions/{id}/teams/{teamId} | owner | Edit team, change owner (teams) | seq-teams-owners |
| 19 | DELETE /api/v1/auctions/{id}/teams/{teamId} | owner | Edit team: Remove (teams) | seq-teams-owners |
| 20 | PUT /api/v1/auctions/{id}/teams/{teamId}/logo | owner | Team logo picker (teams) | seq-teams-owners |
| 21 | GET /api/v1/auctions/{id}/teams/{teamId}/logo | public | Every team row (image loader) | seq-results |
| 22 | POST /api/v1/auctions/{id}/teams/{teamId}/accept | team owner | Invitation: Accept (invite) | seq-teams-owners |
| 23 | POST /api/v1/auctions/{id}/teams/{teamId}/reject | team owner | Invitation: Decline (invite) | seq-teams-owners |
| 24 | POST /api/v1/auctions/{id}/players | owner | Add player (players) | seq-players-bulk |
| 25 | GET /api/v1/auctions/{id}/players | public | Players list with filters (players, auctions) | seq-players-bulk |
| 26 | GET /api/v1/auctions/{id}/players/{playerId} | public | Player details (players) | seq-players-bulk |
| 27 | PUT /api/v1/auctions/{id}/players/{playerId} | owner | Edit player (players) | seq-players-bulk |
| 28 | DELETE /api/v1/auctions/{id}/players/{playerId} | owner | Edit player: Remove (players) | seq-players-bulk |
| 29 | POST /api/v1/auctions/{id}/players/{playerId}/make-available | owner | Live room: Unsold list, Bring back (live) | seq-start-lots-complete |
| 30 | PUT /api/v1/auctions/{id}/players/{playerId}/photo | owner | Player photo: camera or picker (players) | seq-players-bulk |
| 31 | GET /api/v1/auctions/{id}/players/{playerId}/photo | public | Every player row and card (image loader) | seq-players-bulk |
| 32 | POST /api/v1/auctions/{id}/players/bulk | owner | Bulk upload (players) | seq-players-bulk |
| 33 | GET /api/v1/auctions/{id}/players/bulk/{jobId} | owner | Bulk upload progress and row errors (players) | seq-players-bulk |
| 34 | POST /api/v1/auctions/{id}/lots | owner | Live room: Next player (live) | seq-start-lots-complete |
| 35 | POST /api/v1/auctions/{id}/lots/current/bids | team owner | Live room: bid buttons (live) | seq-app-live-bidding |
| 36 | POST /api/v1/auctions/{id}/lots/current/sold | owner | Live room: Sold (live) | seq-start-lots-complete |
| 37 | POST /api/v1/auctions/{id}/lots/current/unsold | owner | Live room: Unsold (live) | seq-start-lots-complete |
| 38 | GET /api/v1/auctions/{id}/live/state | public | Live room: first paint and fallback poll (live) | seq-app-live-bidding |
| 39 | GET /api/v1/auctions/{id}/live (SSE) | public | Live room stream (live) | seq-app-live-bidding |
| 40 | GET /api/v1/auctions/{id}/results/players | public | Results: All players (results) | seq-results |
| 41 | GET /api/v1/auctions/{id}/results/mvp | public | Results: MVP (results) | seq-results |
| 42 | GET /api/v1/auctions/{id}/results/players/{playerId} | public | Player card with bid history (results) | seq-results |

Phase B (ADR-0025, new): PUT and DELETE /api/v1/me/push-token, GET /api/v1/client-config (seq-push-invite).

"owner" means the auctioneer who owns the auction; the backend checks it (NOT_AUCTION_OWNER). Every registered user holds the AUCTIONEER role, so one app serves auctioneers, team owners and players; the screens shown follow `myRoles` from GET /auctions.

## Feature modules (phase A)
login, auctions, setup, teams, players, invite, live, results, settings; core/api, core/auth, core/model.
