package com.cricketauction.auction.internal;

import com.cricketauction.common.security.TokenClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Auction CRUD and participation list endpoints (FEAT-002) and Start (FEAT-008).
 * Single-auction {@code GET} is public (optional bearer token computes {@code canManage});
 * create, list, edit, delete and start require an {@code AUCTIONEER} bearer token.
 */
@RestController
@RequestMapping("/api/v1/auctions")
class AuctionController {

    private final AuctionService auctions;

    AuctionController(AuctionService auctions) {
        this.auctions = auctions;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Create a DRAFT auction")
    ResponseEntity<AuctionResponse> create(@RequestBody AuctionRequest request, @AuthenticationPrincipal Jwt jwt) {
        AuctionValidator.ValidAuction valid = AuctionValidator.validateCreate(request);
        // FEAT-029 BR-3: a guest (token claim guest = true, ADR-0026) may own one auction that is not COMPLETED
        AuctionResponse created = TokenClaims.isGuest(jwt)
                ? auctions.createAsGuest(userId(jwt), valid)
                : auctions.create(userId(jwt), valid);
        return ResponseEntity.created(URI.create("/api/v1/auctions/" + created.id())).body(created);
    }

    @GetMapping("/{id}")
    @Operation(summary = "View an auction (public; bearer token optional)",
            description = "In DRAFT the auction carries startReadiness { teams, players (not SOLD), minPlayersToStart, "
                    + "ownersAccepted, ownersPending, ownersRejected, eligible }; for the auctioneer it also carries "
                    + "actionItems [ { code: ADD_TEAMS | OWNERS_PENDING | OWNERS_REJECTED | ADD_PLAYERS, count, message } ] "
                    + "([] when ready to start). Neither key is present in LIVE or COMPLETED (FEAT-017).")
    AuctionResponse get(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        Long actingUserId = jwt == null ? null : userId(jwt);
        return auctions.get(id, actingUserId);
    }

    @GetMapping
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "List auctions the caller takes part in",
            description = "Items carry myRoles (AUCTIONEER, TEAM_OWNER, PLAYER) and myTeam { id, name, ownerStatus } "
                    + "for a team owner, declined invitations included (filter with ?role=TEAM_OWNER). Auctions "
                    + "where a player is linked to the caller's number carry PLAYER, in every status (filter "
                    + "with ?role=PLAYER, FEAT-021); an auction appears once with all the caller's roles, in the "
                    + "order AUCTIONEER, TEAM_OWNER, PLAYER. The caller's own DRAFT items also carry "
                    + "actionItems, as on the auction GET (FEAT-017).")
    AuctionPageResponse list(
            @Parameter(description = "Repeatable status filter: DRAFT, LIVE, COMPLETED")
            HttpServletRequest http,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size,
            @AuthenticationPrincipal Jwt jwt) {
        AuctionValidator.ListQuery query = AuctionValidator.validateListQuery(
                http.getParameterValues("status"),
                http.getParameterValues("role"),
                page,
                size);
        return auctions.list(userId(jwt), query);
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Replace a DRAFT auction's settings and bid slabs")
    AuctionResponse update(@PathVariable String id, @RequestBody UpdateAuctionRequest request,
                           @AuthenticationPrincipal Jwt jwt) {
        AuctionValidator.ValidUpdate valid = AuctionValidator.validateUpdate(request);
        return auctions.update(id, userId(jwt), valid);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Delete a DRAFT auction")
    ResponseEntity<Void> delete(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        auctions.delete(id, userId(jwt));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Start a DRAFT auction (DRAFT -> LIVE, owner only)",
            description = "No request body: a body or Content-Type, if sent, is ignored. Returns the auction "
                    + "(status LIVE, timing { scheduledStartAt, startedAt }, version + 1) plus startedEarly "
                    + "(startedAt before scheduledStartAt), which appears only in this response. Checks in this "
                    + "order: 401 UNAUTHENTICATED, 403 FORBIDDEN, 404 AUCTION_NOT_FOUND, 403 NOT_AUCTION_OWNER, "
                    + "409 AUCTION_NOT_STARTABLE (not DRAFT), 409 OWNER_HAS_LIVE_AUCTION (with liveAuctionId: the "
                    + "owner's other LIVE auction; one LIVE auction per owner), 409 BULK_UPLOAD_IN_PROGRESS, "
                    + "409 START_PRECONDITIONS_NOT_MET with violations[] in the order "
                    + "NOT_ENOUGH_TEAMS { teams, requiredTeams, teamsToAdd } (fewer than 2 teams; the player rule "
                    + "is then not checked), TEAM_OWNERS_NOT_ACCEPTED { pending, rejected }, NOT_ENOUGH_PLAYERS "
                    + "{ teams, players, requiredPlayers, playersToAdd, suggestedMinPlayersPerTeam, "
                    + "suggestedMaxPlayersPerTeam, suggestedMinAndMaxPlayersPerTeam } (at most one suggestion "
                    + "set); the problem detail is the first violation's. Once LIVE, auction settings, delete, "
                    + "teams, team owners and bulk upload answer 409 AUCTION_LOCKED; single player adds stay "
                    + "open and player edit, delete and photo work only for AVAILABLE players (FEAT-008).")
    AuctionResponse start(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        return auctions.start(id, userId(jwt));
    }

    @PostMapping("/{id}/complete")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Complete a LIVE auction (LIVE -> COMPLETED, owner only)",
            description = "No request body: a body or Content-Type, if sent, is ignored. Marks remaining "
                    + "AVAILABLE players as UNSOLD and locks the auction, teams and players permanently. "
                    + "Checks in this order: 401 UNAUTHENTICATED, 403 FORBIDDEN, 404 AUCTION_NOT_FOUND, "
                    + "403 NOT_AUCTION_OWNER, 409 AUCTION_NOT_COMPLETABLE, 409 BIDDING_IN_PROGRESS (FEAT-010).")
    AuctionResponse complete(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        return auctions.complete(id, userId(jwt));
    }

    private static long userId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
