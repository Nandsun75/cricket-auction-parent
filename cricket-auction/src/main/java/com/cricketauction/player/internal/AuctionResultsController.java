package com.cricketauction.player.internal;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public read-only results endpoints for completed auctions (FEAT-015, ADR-0017).
 */
@RestController
@RequestMapping("/api/v1/auctions/{id}/results")
class AuctionResultsController {

    private final AuctionResultsService results;

    AuctionResultsController(AuctionResultsService results) {
        this.results = results;
    }

    @GetMapping("/mvp")
    @Operation(summary = "List MVP (sold) players of a completed auction (public; bearer token optional)")
    ResultsPageResponse<MvpResultItem> mvp(
            @PathVariable String id,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size) {
        PlayerValidator.PageQuery query = PlayerValidator.validateResultsPage(page, size);
        return results.mvp(id, query);
    }

    @GetMapping("/players")
    @Operation(summary = "List all players with results of a completed auction (public; bearer token optional)")
    ResultsPageResponse<PlayerResultItem> players(
            @PathVariable String id,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size) {
        PlayerValidator.PageQuery query = PlayerValidator.validateResultsPage(page, size);
        return results.players(id, query);
    }
}
