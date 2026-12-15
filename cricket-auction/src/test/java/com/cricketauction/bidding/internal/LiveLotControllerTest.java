package com.cricketauction.bidding.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.TEXT_PLAIN;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.common.web.GlobalExceptionHandler;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatusCounts;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(LiveLotController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class LiveLotControllerTest {

    private static final String AUCTION_ID = "aB3dE5fG7hJ9";
    private static final String LOTS_URL = "/api/v1/auctions/" + AUCTION_ID + "/lots";
    private static final String UNSOLD_URL = LOTS_URL + "/current/unsold";
    private static final String STATE_URL = "/api/v1/auctions/" + AUCTION_ID + "/live/state";
    private static final Instant NOW = Instant.parse("2026-12-20T13:45:00Z");

    @Autowired
    MockMvc mvc;

    @MockitoBean
    LiveLotService lots;

    @Test
    void lotWriteEndpointsRequireTokenAndRoleAuctioneerBeforeMediaAndBodyChecks() throws Exception {
        mvc.perform(post(LOTS_URL))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(post(UNSOLD_URL).contentType(APPLICATION_JSON).content("{\"lotId\":\"x\",\"version\":0}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        RequestPostProcessor owner = jwt().jwt(j -> j.subject("42"))
                .authorities(new SimpleGrantedAuthority("ROLE_TEAM_OWNER"));

        mvc.perform(post(LOTS_URL).with(owner))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(post(UNSOLD_URL).contentType(TEXT_PLAIN).content("not-json").with(owner))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        verifyNoInteractions(lots);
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

        verifyNoInteractions(lots);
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
                new PlayerStatusCounts(7, 0, 0, 0));
        when(lots.getLiveState(AUCTION_ID)).thenReturn(state);

        mvc.perform(get(STATE_URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.auctionStatus").value("DRAFT"))
                .andExpect(jsonPath("$.lot").value((Object) null))
                .andExpect(jsonPath("$.teams[0].maxBid").value((Object) null))
                .andExpect(jsonPath("$.teams[0].canBid").value((Object) null));

        mvc.perform(get(STATE_URL).header("Authorization", "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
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
                new PlayerStatusCounts(6, 1, 0, 0));
    }
}
