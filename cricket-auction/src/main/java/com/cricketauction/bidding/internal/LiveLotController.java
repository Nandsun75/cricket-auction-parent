package com.cricketauction.bidding.internal;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Live lot, bidding and SSE stream endpoints: put up, bid, sold, unsold, live state and live stream
 * (FEAT-007, FEAT-018, FEAT-023).
 */
@RestController
@RequestMapping("/api/v1/auctions/{id}")
class LiveLotController {

    private final LiveLotService lots;
    private final LiveBiddingService bidding;
    private final LiveSseService sse;

    LiveLotController(LiveLotService lots, LiveBiddingService bidding, LiveSseService sse) {
        this.lots = lots;
        this.bidding = bidding;
        this.sse = sse;
    }

    @PostMapping("/lots")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Put up a random AVAILABLE player for live bidding (LIVE auction owner only)")
    ResponseEntity<LiveStateResponse> putUp(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED).body(lots.putUp(id, userId(jwt)));
    }

    @PostMapping(value = "/lots/current/bids", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Place a live bid on the current open lot (accepted team owner only)")
    BidResponse placeBid(
            @PathVariable String id,
            @RequestBody BidRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        LotValidator.ValidBid valid = LotValidator.validateBid(request);
        return bidding.placeBid(id, userId(jwt), valid);
    }

    @PostMapping(value = "/lots/current/sold", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Mark the current open lot sold to the leading team (LIVE auction owner only)")
    SoldResponse markSold(
            @PathVariable String id,
            @RequestBody SoldRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        LotValidator.ValidSold valid = LotValidator.validateSold(request);
        return bidding.markSold(id, userId(jwt), valid);
    }

    @PostMapping(value = "/lots/current/unsold", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Mark the current open lot unsold (LIVE auction owner only, 0 bids)")
    LiveStateResponse markUnsold(
            @PathVariable String id,
            @RequestBody UnsoldRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        LotValidator.ValidUnsold valid = LotValidator.validateUnsold(request);
        return lots.markUnsold(id, userId(jwt), valid);
    }

    @GetMapping("/live/state")
    @Operation(summary = "Read the live state snapshot of an auction (public; bearer token optional)")
    LiveStateResponse getLiveState(@PathVariable String id) {
        return lots.getLiveState(id);
    }

    @GetMapping("/live")
    @Operation(summary = "Subscribe to the live auction updates stream via SSE (public; bearer token optional)")
    SseEmitter live(@PathVariable String id) {
        return sse.subscribe(id);
    }

    private static long userId(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }
}
