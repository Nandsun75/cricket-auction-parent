package com.cricketauction.player.internal;

import io.swagger.v3.oas.annotations.Operation;
import java.net.URI;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Retained players of a team, set by the auctioneer while the auction is DRAFT (FEAT-027, ADR-0027).
 * The price is taken from the team's purse; a retained player is SOLD with {@code retained: true}.
 */
@RestController
@RequestMapping("/api/v1/auctions/{id}/teams/{teamId}/retained")
class RetentionController {

    private final RetentionService retentions;

    RetentionController(RetentionService retentions) {
        this.retentions = retentions;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Retain an AVAILABLE player for a team (DRAFT only)",
            description = "Body { playerId, price, captaincy: CAPTAIN | VICE_CAPTAIN | RETAINED | null }. A team has at "
                    + "most one of each (409 CAPTAINCY_TAKEN). The price is a round amount from the "
                    + "auction's minBid up to the team's remaining purse, and the team must still afford its "
                    + "minimum squad at minBid. The player becomes SOLD to the team with retained: true and the "
                    + "price is added to the team's spend. Needs maxRetainedPerTeam on the auction.")
    ResponseEntity<PlayerResponse> retain(
            @PathVariable String id,
            @PathVariable String teamId,
            @RequestBody RetainPlayerRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        RetentionValidator.ValidRetain valid = RetentionValidator.validateRetain(request);
        PlayerResponse retained = retentions.retain(id, teamId, userId(jwt), valid);
        return ResponseEntity.created(URI.create("/api/v1/auctions/" + id + "/players/" + retained.id()))
                .body(retained);
    }

    @PutMapping(value = "/{playerId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Change a retained player's price and captaincy (DRAFT only)",
            description = "Body { price, captaincy }; captaincy replaces the current one, null clears it, a missing key keeps it "
                    + "(409 CAPTAINCY_TAKEN if taken). The difference is taken from or refunded to the "
                    + "team's purse.")
    PlayerResponse change(
            @PathVariable String id,
            @PathVariable String teamId,
            @PathVariable String playerId,
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal Jwt jwt) {
        RetentionValidator.ValidChange valid = RetentionValidator.validateChange(ChangeRetainedRequest.from(body));
        return retentions.change(id, teamId, playerId, userId(jwt), valid);
    }

    @DeleteMapping("/{playerId}")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Release a retained player (DRAFT only)",
            description = "The full price is refunded to the team's purse and the player is AVAILABLE again.")
    ResponseEntity<Void> release(
            @PathVariable String id,
            @PathVariable String teamId,
            @PathVariable String playerId,
            @AuthenticationPrincipal Jwt jwt) {
        retentions.release(id, teamId, playerId, userId(jwt));
        return ResponseEntity.noContent().build();
    }

    private static long userId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
