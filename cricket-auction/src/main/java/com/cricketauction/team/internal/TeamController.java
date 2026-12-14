package com.cricketauction.team.internal;

import io.swagger.v3.oas.annotations.Operation;
import java.net.URI;
import java.util.List;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * Team CRUD endpoints under an auction (FEAT-003).
 * Reads are public (optional bearer token computes {@code owner.phoneMasked});
 * writes require an {@code AUCTIONEER} bearer token.
 */
@RestController
@RequestMapping("/api/v1/auctions/{id}/teams")
class TeamController {

    private final TeamService teams;

    TeamController(TeamService teams) {
        this.teams = teams;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Add a team to a DRAFT auction")
    ResponseEntity<TeamResponse> create(
            @PathVariable("id") String auctionId,
            @RequestBody TeamRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        TeamValidator.ValidTeam valid = TeamValidator.validateCreate(request);
        TeamResponse created = teams.create(auctionId, userId(jwt), valid);
        URI location = URI.create("/api/v1/auctions/" + created.auctionId() + "/teams/" + created.id());
        return ResponseEntity.created(location).body(created);
    }

    @GetMapping
    @Operation(summary = "List all teams of an auction in creation order (public; bearer token optional)")
    List<TeamResponse> list(@PathVariable("id") String auctionId, @AuthenticationPrincipal Jwt jwt) {
        Long actingUserId = jwt == null ? null : userId(jwt);
        return teams.list(auctionId, actingUserId);
    }

    @GetMapping("/{teamId}")
    @Operation(summary = "View a single team of an auction (public; bearer token optional)")
    TeamResponse get(
            @PathVariable("id") String auctionId,
            @PathVariable String teamId,
            @AuthenticationPrincipal Jwt jwt) {
        Long actingUserId = jwt == null ? null : userId(jwt);
        return teams.get(auctionId, teamId, actingUserId);
    }

    @PutMapping(value = "/{teamId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Edit a team of a DRAFT auction")
    TeamResponse update(
            @PathVariable("id") String auctionId,
            @PathVariable String teamId,
            @RequestBody UpdateTeamRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        TeamValidator.ValidUpdate valid = TeamValidator.validateUpdate(request);
        return teams.update(auctionId, teamId, userId(jwt), valid);
    }

    @DeleteMapping("/{teamId}")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Remove a team from a DRAFT auction")
    ResponseEntity<Void> delete(
            @PathVariable("id") String auctionId,
            @PathVariable String teamId,
            @AuthenticationPrincipal Jwt jwt) {
        teams.delete(auctionId, teamId, userId(jwt));
        return ResponseEntity.noContent().build();
    }

    private static long userId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
