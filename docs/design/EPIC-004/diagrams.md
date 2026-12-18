# EPIC-004 diagrams (Mermaid sources)

The Notion feature page shows these diagrams. PNG exports were not made in this pass (no Playwright on the design machine);
the lead can export them with the diagram-design skill later.

## HLD
```mermaid
flowchart LR
  App[Android app / web viewer] -->|REST /api/v1| API
  App -->|SSE /live| API
  subgraph API[cricket-auction modular monolith]
    AUTH[auth: guest session, upgrade, GuestMerged]
    AUC[auction: image, maxRetainedPerTeam, guest limit, owner move]
    TEAM[team: purse refund]
    PLAYER[player: retained, captaincy, choose lot player, late link]
    BID[bidding: pick next player, viewer count]
    MEDIA[media: blobs]
  end
  AUTH -- GuestMerged event --> AUC
  PLAYER -- TeamPurses.recordPurchase / refundPurchase --> TEAM
  BID -- PlayerLots.putUp(playerId) --> PLAYER
  AUC -- BlobStorage --> MEDIA
  API --> PG[(PostgreSQL)]
  MEDIA --> S3[(MinIO / S3)]
```

## Flow: put up a chosen player
```mermaid
sequenceDiagram
  participant A as Auctioneer app
  participant C as LiveLotController
  participant S as LiveLotService
  participant P as PlayerLots (player)
  participant H as LiveSseHub
  A->>C: POST /auctions/{id}/lots {playerId?}
  C->>S: putUp(id, user, playerId)
  S->>S: owner + LIVE check, per-auction lock, no open lot
  S->>P: putUp(auctionId, playerId) in tx with guard lock
  alt playerId given
    P-->>S: player AVAILABLE -> IN_BIDDING
    Note over P: 404 PLAYER_NOT_FOUND / 409 PLAYER_NOT_AVAILABLE
  else no playerId
    P-->>S: random AVAILABLE player (as today)
  end
  S->>H: lot-opened
  S-->>A: 201 live state
```

## Flow: retain a player
```mermaid
sequenceDiagram
  participant A as Auctioneer app
  participant C as RetentionController (player)
  participant G as AuctionGuard
  participant T as TeamPurses (team)
  participant R as PlayerRepository
  A->>C: POST /auctions/{id}/teams/{teamId}/retained {playerId, price, captaincy?}
  C->>G: lockForChange(RETENTIONS) -> DRAFT, owner
  C->>R: player AVAILABLE in auction? team retained count < N?
  C->>T: recordPurchase(team, price)
  Note over T: 409 PURSE_EXCEEDED / SQUAD_FULL
  C->>R: status SOLD, retained, captaincy, sold_* columns
  C-->>A: 201 player
```

## Flow: guest session and upgrade
```mermaid
sequenceDiagram
  participant A as App
  participant AU as AuthController
  participant DB as auth tables
  participant AC as auction module
  A->>AU: POST /auth/guest {firstName}
  AU->>DB: per-IP limit, insert auth_user kind GUEST, session
  AU-->>A: 201 tokens (guest=true)
  A->>AU: POST /auth/register or /login (Bearer guest token)
  A->>AU: POST .../verify {code}
  alt new phone (register)
    AU->>DB: guest row becomes REGISTERED (same user id)
  else existing account (login)
    AU->>DB: delete guest row and sessions
    AU-)AC: GuestMerged(guestId, userId) after commit
    AC->>AC: move auctions to userId
  end
  AU-->>A: 200 registered session
```

## Flow: live viewer count
```mermaid
sequenceDiagram
  participant V as Viewer
  participant H as LiveSseHub
  V->>H: GET /auctions/{id}/live
  H->>H: auction connection count +1
  H-->>V: snapshot (viewers = n)
  loop heartbeat tick (5 s)
    H-->>V: event viewers {count} if changed since last send
  end
```
