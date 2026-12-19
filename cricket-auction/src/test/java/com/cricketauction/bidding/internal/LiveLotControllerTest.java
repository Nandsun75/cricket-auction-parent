package com.cricketauction.bidding.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.http.MediaType.TEXT_EVENT_STREAM;
import static org.springframework.http.MediaType.TEXT_PLAIN;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.common.web.GlobalExceptionHandler;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatusCounts;
import com.cricketauction.team.TeamPurse;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@WebMvcTest(LiveLotController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class LiveLotControllerTest {

    private static final String AUCTION_ID = "aB3dE5fG7hJ9";
    private static final String LOTS_URL = "/api/v1/auctions/" + AUCTION_ID + "/lots";
    private static final String BIDS_URL = LOTS_URL + "/current/bids";
    private static final String SOLD_URL = LOTS_URL + "/current/sold";
    private static final String UNSOLD_URL = LOTS_URL + "/current/unsold";
    private static final String STATE_URL = "/api/v1/auctions/" + AUCTION_ID + "/live/state";
    private static final String LIVE_URL = "/api/v1/auctions/" + AUCTION_ID + "/live";
    private static final Instant NOW = Instant.parse("2026-12-20T13:45:00Z");

    @Autowired
    MockMvc mvc;

    @MockitoBean
    LiveLotService lots;

    @MockitoBean
    LiveBiddingService bidding;

    @MockitoBean
    LiveSseService sse;

    @Test
    void lotWriteEndpointsRequireTokenAndRoleAuctioneerBeforeMediaAndBodyChecks() throws Exception {
        mvc.perform(post(LOTS_URL))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(post(UNSOLD_URL).contentType(APPLICATION_JSON).content("{\"lotId\":\"x\",\"version\":0}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"x\",\"version\":0,\"amount\":1000}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(post(SOLD_URL).contentType(APPLICATION_JSON).content("{\"lotId\":\"x\",\"version\":0}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        RequestPostProcessor nonAuctioneer = jwt().jwt(j -> j.subject("42"))
                .authorities(new SimpleGrantedAuthority("ROLE_TEAM_OWNER"));

        mvc.perform(post(LOTS_URL).with(nonAuctioneer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(post(UNSOLD_URL).contentType(TEXT_PLAIN).content("not-json").with(nonAuctioneer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(post(BIDS_URL).contentType(TEXT_PLAIN).content("not-json").with(nonAuctioneer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(post(SOLD_URL).contentType(TEXT_PLAIN).content("not-json").with(nonAuctioneer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        verifyNoInteractions(lots, bidding);
    }

    @Test
    void putUpIgnoresBodyAndContentTypeAndReturns201() throws Exception {
        LiveStateResponse state = sampleOpenState();
        when(lots.putUp(AUCTION_ID, 42L)).thenReturn(state);

        mvc.perform(post(LOTS_URL).contentType(TEXT_PLAIN).content("ignored body").with(auctioneer("42")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.seq").value(1))
                .andExpect(jsonPath("$.auctionStatus").value("LIVE"))
                .andExpect(jsonPath("$.lot.lotId").value("lot-uuid-1"))
                .andExpect(jsonPath("$.lot.openingPrice").value(1000))
                .andExpect(jsonPath("$.lot.currentPrice").value((Object) null))
                .andExpect(jsonPath("$.lot.leadingTeamId").value((Object) null))
                .andExpect(jsonPath("$.lot.version").value(0))
                .andExpect(jsonPath("$.lot.state").value("OPEN"))
                .andExpect(jsonPath("$.lot.bidOptions[0]").value(1000))
                .andExpect(jsonPath("$.lot.bidOptions[1]").value(1500))
                .andExpect(jsonPath("$.lot.bidOptions[2]").value(2500))
                .andExpect(jsonPath("$.lot.currentRaise").value(500));
    }

    @Test
    void putUpPassesTheChosenPlayerIdFromAJsonBody() throws Exception {
        LiveStateResponse state = sampleOpenState();
        when(lots.putUp(AUCTION_ID, 42L, 41L)).thenReturn(state);

        mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content("{\"playerId\":41}")
                        .with(auctioneer("42")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lot.lotId").value("lot-uuid-1"));

        mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content("{\"playerId\":\"41\"}")
                        .with(auctioneer("42")))
                .andExpect(status().isCreated());

        verify(lots, times(2)).putUp(AUCTION_ID, 42L, 41L);
        verify(lots, never()).putUp(AUCTION_ID, 42L);
    }

    @Test
    void putUpWithoutAPlayerIdInTheJsonBodyStaysARandomPick() throws Exception {
        when(lots.putUp(AUCTION_ID, 42L)).thenReturn(sampleOpenState());

        for (String body : List.of("", "null", "{}", "{\"playerId\":null}")) {
            mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content(body).with(auctioneer("42")))
                    .andExpect(status().isCreated());
        }
        mvc.perform(post(LOTS_URL).with(auctioneer("42"))).andExpect(status().isCreated());

        verify(lots, times(5)).putUp(AUCTION_ID, 42L);
        verify(lots, never()).putUp(eq(AUCTION_ID), eq(42L), any());
    }

    @Test
    void putUpPassesAnUnknownPlayerIdOnSoTheServiceAnswers404AfterTheAuctionChecks() throws Exception {
        when(lots.putUp(AUCTION_ID, 42L, LotValidator.NO_SUCH_PLAYER))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found."));

        mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content("{\"playerId\":\"0b6f-not-an-id\"}")
                        .with(auctioneer("42")))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));
    }

    @Test
    void putUpRejectsMalformedJsonAndWrongPlayerIdTypesAfterTheRoleCheck() throws Exception {
        RequestPostProcessor nonAuctioneer = jwt().jwt(j -> j.subject("42"))
                .authorities(new SimpleGrantedAuthority("ROLE_TEAM_OWNER"));
        mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content("{bad").with(nonAuctioneer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        for (String badBody : List.of("{bad", "[]", "\"str\"")) {
            mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content(badBody).with(auctioneer("42")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content("{\"playerId\":true}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("playerId"));

        verifyNoInteractions(lots);
    }

    @Test
    void putUpRendersPlayerNotAvailableWithTheLiveState() throws Exception {
        when(lots.putUp(AUCTION_ID, 42L, 41L)).thenThrow(
                new ApiException(HttpStatus.CONFLICT, "PLAYER_NOT_AVAILABLE", "Not available.")
                        .withProperty("state", sampleOpenState()));

        mvc.perform(post(LOTS_URL).contentType(APPLICATION_JSON).content("{\"playerId\":41}")
                        .with(auctioneer("42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_AVAILABLE"))
                .andExpect(jsonPath("$.state.lot.lotId").value("lot-uuid-1"));
    }

    @Test
    void unsoldEnforces415And400StrictJsonChecks() throws Exception {
        mvc.perform(post(UNSOLD_URL).contentType(TEXT_PLAIN).content("{\"lotId\":\"x\",\"version\":0}")
                        .with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));

        for (String badBody : List.of("", "null", "[]", "\"str\"", "{bad")) {
            mvc.perform(post(UNSOLD_URL).contentType(APPLICATION_JSON).content(badBody).with(auctioneer("42")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        mvc.perform(post(UNSOLD_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":123,\"version\":\"0\"}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));

        mvc.perform(post(UNSOLD_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-1\",\"version\":-1}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("version"));

        verifyNoInteractions(lots, bidding);
    }

    @Test
    void bidsEnforce415And400StrictJsonWhilePassingZeroAndNegativeAmountsToService() throws Exception {
        mvc.perform(post(BIDS_URL).contentType(TEXT_PLAIN)
                        .content("{\"lotId\":\"x\",\"version\":0,\"amount\":1000}")
                        .with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));

        for (String badBody : List.of("", "null", "[]", "\"str\"", "{bad")) {
            mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON).content(badBody).with(auctioneer("42")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-1\",\"version\":0,\"amount\":\"1000\"}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("amount"));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-1\",\"version\":0,\"amount\":1000.5}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("amount"));

        verifyNoInteractions(bidding);

        when(bidding.placeBid(eq(AUCTION_ID), eq(42L), any()))
                .thenThrow(new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BID_AMOUNT", "Invalid."));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-1\",\"version\":0,\"amount\":0}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_BID_AMOUNT"));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-1\",\"version\":0,\"amount\":-500}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_BID_AMOUNT"));

        verify(bidding).placeBid(AUCTION_ID, 42L, new LotValidator.ValidBid("lot-1", 0L, 0L));
        verify(bidding).placeBid(AUCTION_ID, 42L, new LotValidator.ValidBid("lot-1", 0L, -500L));
    }

    @Test
    void bidsSerializeAcceptedAlreadyLeadingAndBidAboveMaxBidExtensions() throws Exception {
        LiveStateResponse state = sampleOpenState();
        when(bidding.placeBid(AUCTION_ID, 42L, new LotValidator.ValidBid("lot-uuid-1", 0L, 1000L)))
                .thenReturn(BidResponse.accepted(state));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-uuid-1\",\"version\":0,\"amount\":1000}")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true))
                .andExpect(jsonPath("$.reason").doesNotExist())
                .andExpect(jsonPath("$.seq").value(1))
                .andExpect(jsonPath("$.auctionStatus").value("LIVE"))
                .andExpect(jsonPath("$.lot.lotId").value("lot-uuid-1"))
                .andExpect(jsonPath("$.teams[0].teamId").value(7))
                .andExpect(jsonPath("$.counts.available").value(6));

        when(bidding.placeBid(AUCTION_ID, 42L, new LotValidator.ValidBid("lot-uuid-1", 1L, 1500L)))
                .thenReturn(BidResponse.alreadyLeading(state));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-uuid-1\",\"version\":1,\"amount\":1500}")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(false))
                .andExpect(jsonPath("$.reason").value("ALREADY_LEADING"))
                .andExpect(jsonPath("$.lot.lotId").value("lot-uuid-1"));

        when(bidding.placeBid(AUCTION_ID, 42L, new LotValidator.ValidBid("lot-uuid-1", 1L, 7000L)))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "BID_ABOVE_MAX_BID", "Above max bid.")
                        .withProperty("maxBid", 6000L)
                        .withProperty("state", state));

        mvc.perform(post(BIDS_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-uuid-1\",\"version\":1,\"amount\":7000}")
                        .with(auctioneer("42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BID_ABOVE_MAX_BID"))
                .andExpect(jsonPath("$.maxBid").value(6000))
                .andExpect(jsonPath("$.state.lot.lotId").value("lot-uuid-1"));
    }

    @Test
    void soldEnforces415And400StrictJsonAndSerializes200And503() throws Exception {
        mvc.perform(post(SOLD_URL).contentType(TEXT_PLAIN).content("{\"lotId\":\"x\",\"version\":0}")
                        .with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));

        mvc.perform(post(SOLD_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"\",\"version\":-1}")
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));

        verifyNoInteractions(bidding);

        SoldResponse sold = new SoldResponse(
                new SaleSummary(41L, 8L, 2_000L, Instant.parse("2026-12-20T13:47:10Z"), 2),
                TeamPurse.of(15_000L, 2_000L, 1, 4));
        when(bidding.markSold(AUCTION_ID, 42L, new LotValidator.ValidSold("lot-uuid-1", 2L))).thenReturn(sold);

        mvc.perform(post(SOLD_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-uuid-1\",\"version\":2}")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sale.playerId").value(41))
                .andExpect(jsonPath("$.sale.teamId").value(8))
                .andExpect(jsonPath("$.sale.price").value(2000))
                .andExpect(jsonPath("$.sale.soldAt").value("2026-12-20T13:47:10Z"))
                .andExpect(jsonPath("$.sale.bidCount").value(2))
                .andExpect(jsonPath("$.purse.budget").value(15000))
                .andExpect(jsonPath("$.purse.spent").value(2000))
                .andExpect(jsonPath("$.purse.remaining").value(13000))
                .andExpect(jsonPath("$.purse.squadSize").value(1))
                .andExpect(jsonPath("$.purse.maxPlayers").value(4));

        when(bidding.markSold(AUCTION_ID, 42L, new LotValidator.ValidSold("lot-uuid-2", 1L)))
                .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SALE_NOT_SAVED", "Retry."));

        mvc.perform(post(SOLD_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-uuid-2\",\"version\":1}")
                        .with(auctioneer("42")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("SALE_NOT_SAVED"));
    }

    @Test
    void unsoldSerializes409StateExtensionAnd200WithNullLot() throws Exception {
        LiveStateResponse openState = sampleOpenState();
        when(lots.markUnsold(eq(AUCTION_ID), eq(42L), any()))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "LOT_HAS_BIDS", "Has bids.")
                        .withProperty("state", openState));

        mvc.perform(post(UNSOLD_URL).contentType(APPLICATION_JSON)
                        .content("{\"lotId\":\"lot-uuid-1\",\"version\":0}")
                        .with(auctioneer("42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("LOT_HAS_BIDS"))
                .andExpect(jsonPath("$.state.lot.lotId").value("lot-uuid-1"))
                .andExpect(jsonPath("$.state.counts.available").value(6));
    }

    @Test
    void liveStateIsPublicAndRejectsMalformedBearerTokenWith401() throws Exception {
        LiveStateResponse state = new LiveStateResponse(
                0L,
                AuctionStatus.DRAFT,
                null,
                List.of(new LiveTeamResponse(7L, "Hawks", null, 15_000L, 0, 4, null, null)),
                new PlayerStatusCounts(7, 0, 0, 0),
                0);
        when(lots.getLiveState(AUCTION_ID)).thenReturn(state);

        mvc.perform(get(STATE_URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.auctionStatus").value("DRAFT"))
                .andExpect(jsonPath("$.viewers").value(0))
                .andExpect(jsonPath("$.lot").value((Object) null))
                .andExpect(jsonPath("$.teams[0].maxBid").value((Object) null))
                .andExpect(jsonPath("$.teams[0].canBid").value((Object) null));

        mvc.perform(get(STATE_URL).header("Authorization", "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
    }

    @Test
    void liveStreamIsPublicAndReturnsProblemJsonFor401And404And503EvenWithEventStreamAccept() throws Exception {
        SseEmitter emitter = new SseEmitter(0L);
        emitter.send(SseEmitter.event().id("1").name("snapshot").data(sampleOpenState()));
        emitter.complete();
        when(sse.subscribe(AUCTION_ID)).thenReturn(emitter);

        MvcResult asyncResult = mvc.perform(get(LIVE_URL).accept(TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();
        mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(TEXT_EVENT_STREAM));

        mvc.perform(get(LIVE_URL).accept(TEXT_EVENT_STREAM).header("Authorization", "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        when(sse.subscribe("ZZZZZZZZZZZZ"))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found."));
        mvc.perform(get("/api/v1/auctions/ZZZZZZZZZZZZ/live").accept(TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("AUCTION_NOT_FOUND"));

        when(sse.subscribe(AUCTION_ID))
                .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LIVE_CONNECTIONS_FULL", "Full."));
        mvc.perform(get(LIVE_URL).accept(TEXT_EVENT_STREAM))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("LIVE_CONNECTIONS_FULL"));
    }

    private static RequestPostProcessor auctioneer(String userId) {
        return jwt().jwt(j -> j.subject(userId))
                .authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }

    private static LiveStateResponse sampleOpenState() {
        return new LiveStateResponse(
                1L,
                AuctionStatus.LIVE,
                new LiveLotResponse(
                        "lot-uuid-1",
                        new LivePlayerResponse(41L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, null),
                        1000L,
                        null,
                        null,
                        0L,
                        LotState.OPEN,
                        NOW,
                        List.of(),
                        List.of(1000L, 1500L, 2500L),
                        500L),
                List.of(new LiveTeamResponse(7L, "Hawks", null, 15_000L, 0, 4, 13_000L, true)),
                new PlayerStatusCounts(6, 1, 0, 0),
                2);
    }
}
