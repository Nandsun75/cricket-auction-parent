package com.cricketauction.player.internal;

import com.cricketauction.media.StoredBlob;
import com.cricketauction.player.PlayerStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import org.springframework.http.CacheControl;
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
import org.springframework.web.multipart.MultipartFile;

/**
 * Player CRUD and photo endpoints (FEAT-004).
 * Reads are public (optional bearer token exposes {@code phone} to the auction owner only);
 * writes require an {@code AUCTIONEER} bearer token.
 */
@RestController
@RequestMapping("/api/v1/auctions/{id}/players")
class PlayerController {

    private final PlayerService players;

    PlayerController(PlayerService players) {
        this.players = players;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Add a player to an auction",
            description = "When phone is an Indian mobile number (10 digits starting 6-9) that a registered "
                    + "user has, the player is linked to that user and the auction appears in the user's "
                    + "auction list with myRoles PLAYER (FEAT-021). The response does not show the link.")
    ResponseEntity<PlayerResponse> create(
            @PathVariable String id,
            @RequestBody CreatePlayerRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        PlayerValidator.ValidPlayer valid = PlayerValidator.validateCreate(request);
        PlayerResponse created = players.create(id, userId(jwt), valid);
        return ResponseEntity.created(URI.create("/api/v1/auctions/" + id + "/players/" + created.id()))
                .body(created);
    }

    @GetMapping
    @Operation(summary = "List players of an auction (public; bearer token optional)",
            description = "A SOLD player also carries soldPrice, soldTeamId and soldAt, so ?soldTeamId= gives a "
                    + "team's squad with what each player cost, also while the auction is LIVE.")
    @Parameter(name = "status", in = ParameterIn.QUERY, required = false,
            description = "Repeat to match any of several statuses, e.g. ?status=SOLD&status=UNSOLD",
            array = @ArraySchema(schema = @Schema(implementation = PlayerStatus.class)))
    List<PlayerResponse> list(
            @PathVariable String id,
            HttpServletRequest http,
            @RequestParam(required = false) String soldTeamId,
            @AuthenticationPrincipal Jwt jwt) {
        PlayerValidator.ListQuery query = PlayerValidator.validateListQuery(
                http.getParameterValues("status"), soldTeamId);
        Long actingUserId = jwt == null ? null : userId(jwt);
        return players.list(id, actingUserId, query);
    }

    @GetMapping("/{playerId}")
    @Operation(summary = "Get a player of an auction (public; bearer token optional)")
    PlayerResponse get(
            @PathVariable String id,
            @PathVariable String playerId,
            @AuthenticationPrincipal Jwt jwt) {
        Long actingUserId = jwt == null ? null : userId(jwt);
        return players.get(id, playerId, actingUserId);
    }

    @PutMapping(value = "/{playerId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Replace an AVAILABLE player",
            description = "The link to a registered user follows the phone: a new number links to its user, "
                    + "or unlinks when it is not registered, is not an Indian mobile number or is removed "
                    + "(FEAT-021). The response does not show the link.")
    PlayerResponse update(
            @PathVariable String id,
            @PathVariable String playerId,
            @RequestBody UpdatePlayerRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        PlayerValidator.ValidUpdate valid = PlayerValidator.validateUpdate(request);
        return players.update(id, playerId, userId(jwt), valid);
    }

    @DeleteMapping("/{playerId}")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Remove an AVAILABLE player")
    ResponseEntity<Void> delete(
            @PathVariable String id,
            @PathVariable String playerId,
            @AuthenticationPrincipal Jwt jwt) {
        players.delete(id, playerId, userId(jwt));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{playerId}/make-available")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Return an UNSOLD player to AVAILABLE while the auction is LIVE")
    PlayerResponse makeAvailable(
            @PathVariable String id,
            @PathVariable String playerId,
            @AuthenticationPrincipal Jwt jwt) {
        return players.makeAvailable(id, playerId, userId(jwt));
    }

    @PutMapping(value = "/{playerId}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Upload or replace an AVAILABLE player's photo (JPEG/PNG, max 5 MB)")
    PlayerResponse uploadPhoto(
            @PathVariable String id,
            @PathVariable String playerId,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal Jwt jwt) {
        PlayerValidator.ValidatedPhoto photo = PlayerValidator.validatePhoto(file);
        return players.uploadPhoto(id, playerId, userId(jwt), photo);
    }

    @GetMapping("/{playerId}/photo")
    @Operation(summary = "Download a player's photo (public)")
    ResponseEntity<byte[]> getPhoto(@PathVariable String id, @PathVariable String playerId) {
        StoredBlob blob = players.getPhoto(id, playerId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(blob.contentType()))
                .cacheControl(CacheControl.noStore())
                .body(blob.bytes());
    }

    private static long userId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
