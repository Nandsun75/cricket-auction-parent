package com.cricketauction.auction.internal;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.TEXT_PLAIN;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.AuctionTiming;
import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.common.web.GlobalExceptionHandler;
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

@WebMvcTest(AuctionController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class AuctionControllerTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final String VALID_CREATE_JSON = """
            {
              "name": "City Premier League 2027",
              "scheduledStartAt": "2027-01-20T13:30:00Z",
              "budgetPerTeam": 100000,
              "minPlayersPerTeam": 11,
              "maxPlayersPerTeam": 15,
              "minBid": 1000,
              "bidIncrement": 500
            }
            """;

    @Autowired
    MockMvc mvc;

    @MockitoBean
    AuctionService auctions;

    @Test
    void protectedEndpointsRequireRoleAuctioneerAndCheckRoleBeforeMediaType() throws Exception {
        RequestPostProcessor viewer = jwt().jwt(j -> j.subject("42"))
                .authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));

        // 403 FORBIDDEN on create, list, edit, delete (D-5) — even when Content-Type is wrong (BR-18)
        mvc.perform(post("/api/v1/auctions").contentType(TEXT_PLAIN).content("hi").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(get("/api/v1/auctions").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(put("/api/v1/auctions/" + PUBLIC_ID).contentType(TEXT_PLAIN).content("hi").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(delete("/api/v1/auctions/" + PUBLIC_ID).with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        verifyNoInteractions(auctions);
    }

    @Test
    void protectedEndpointsRejectAnonymousWith401() throws Exception {
        mvc.perform(post("/api/v1/auctions").contentType(APPLICATION_JSON).content(VALID_CREATE_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(get("/api/v1/auctions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        // Bulk job GETs must stay authenticated (ADR-0017 exclusion from public players GET)
        mvc.perform(get("/api/v1/auctions/" + PUBLIC_ID + "/players/bulk/99"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
    }

    @Test
    void createReturns201WithLocationHeader() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        Instant start = Instant.parse("2027-01-20T13:30:00Z");
        when(auctions.create(eq(42L), any())).thenReturn(new AuctionResponse(
                PUBLIC_ID, "City Premier League 2027", AuctionStatus.DRAFT,
                100_000L, 11, 15, 1_000L, 500L, List.of(), 0L, now, now, true,
                new AuctionTiming.Draft(start, now, false, 0L), null, null, null));

        mvc.perform(post("/api/v1/auctions")
                        .contentType(APPLICATION_JSON)
                        .content(VALID_CREATE_JSON)
                        .with(auctioneer("42")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/auctions/" + PUBLIC_ID))
                .andExpect(jsonPath("$.id").value(PUBLIC_ID))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.canManage").value(true))
                .andExpect(jsonPath("$.timing.scheduledStartAt").value("2027-01-20T13:30:00Z"))
                .andExpect(jsonPath("$.city").doesNotExist())
                .andExpect(jsonPath("$.startReadiness").doesNotExist())
                .andExpect(jsonPath("$.actionItems").doesNotExist());
    }

    @Test
    void unreadableAndNonObjectBodiesReturn400WithoutFieldErrorsAndBadMediaTypeReturns415() throws Exception {
        for (String badBody : List.of("", "null", "[]", "\"str\"", "{bad")) {
            mvc.perform(post("/api/v1/auctions")
                            .contentType(APPLICATION_JSON)
                            .content(badBody)
                            .with(auctioneer("42")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        mvc.perform(post("/api/v1/auctions")
                        .contentType(TEXT_PLAIN)
                        .content(VALID_CREATE_JSON)
                        .with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void publicGetAllowsAnonymousAndPassesOptionalUserIdWhenAuthenticated() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        Instant start = Instant.parse("2027-01-20T13:30:00Z");
        when(auctions.get(eq(PUBLIC_ID), isNull())).thenReturn(new AuctionResponse(
                PUBLIC_ID, "CPL", AuctionStatus.DRAFT,
                100_000L, 11, 15, 1_000L, 500L, List.of(), 0L, now, now, false,
                new AuctionTiming.Draft(start, now, false, 0L),
                new StartReadiness(3, 12, 14, 3, 0, 0, false), null, null));

        mvc.perform(get("/api/v1/auctions/" + PUBLIC_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManage").value(false))
                .andExpect(jsonPath("$.startReadiness.teams").value(3))
                .andExpect(jsonPath("$.startReadiness.players").value(12))
                .andExpect(jsonPath("$.startReadiness.minPlayersToStart").value(14))
                .andExpect(jsonPath("$.startReadiness.ownersAccepted").value(3))
                .andExpect(jsonPath("$.startReadiness.ownersPending").value(0))
                .andExpect(jsonPath("$.startReadiness.ownersRejected").value(0))
                .andExpect(jsonPath("$.startReadiness.eligible").value(false))
                .andExpect(jsonPath("$.actionItems").doesNotExist());

        verify(auctions).get(PUBLIC_ID, null);
    }

    @Test
    void auctioneerGetRendersActionItemsAndAnEmptyListWhenReady() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        Instant start = Instant.parse("2027-01-20T13:30:00Z");
        when(auctions.get(eq(PUBLIC_ID), eq(42L))).thenReturn(new AuctionResponse(
                PUBLIC_ID, "CPL", AuctionStatus.DRAFT,
                100_000L, 4, 5, 1_000L, 500L, List.of(), 0L, now, now, true,
                new AuctionTiming.Draft(start, now, false, 0L),
                new StartReadiness(3, 12, 14, 1, 1, 1, false),
                List.of(new ActionItem(ActionItem.Code.OWNERS_PENDING, 1, "1 team owner(s) haven't accepted yet"),
                        new ActionItem(ActionItem.Code.ADD_PLAYERS, 2,
                                "Add 2 more players or reduce min players per team to 2")), null));
        when(auctions.get(eq("rEaDy5fG7hJ9"), eq(42L))).thenReturn(new AuctionResponse(
                "rEaDy5fG7hJ9", "CPL", AuctionStatus.DRAFT,
                100_000L, 4, 5, 1_000L, 500L, List.of(), 0L, now, now, true,
                new AuctionTiming.Draft(start, now, false, 0L),
                new StartReadiness(3, 14, 14, 3, 0, 0, true), List.of(), null));

        mvc.perform(get("/api/v1/auctions/" + PUBLIC_ID).with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.actionItems.length()").value(2))
                .andExpect(jsonPath("$.actionItems[0].code").value("OWNERS_PENDING"))
                .andExpect(jsonPath("$.actionItems[0].count").value(1))
                .andExpect(jsonPath("$.actionItems[1].code").value("ADD_PLAYERS"))
                .andExpect(jsonPath("$.actionItems[1].message")
                        .value("Add 2 more players or reduce min players per team to 2"));

        mvc.perform(get("/api/v1/auctions/rEaDy5fG7hJ9").with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.startReadiness.eligible").value(true))
                .andExpect(jsonPath("$.actionItems").isArray())
                .andExpect(jsonPath("$.actionItems").isEmpty());
    }

    @Test
    void deleteReturns204() throws Exception {
        mvc.perform(delete("/api/v1/auctions/" + PUBLIC_ID).with(auctioneer("42")))
                .andExpect(status().isNoContent());

        verify(auctions).delete(PUBLIC_ID, 42L);
    }

    @Test
    void startReturnsTheLiveAuctionWithStartedEarlyAndIgnoresABody() throws Exception {
        Instant start = Instant.parse("2027-01-20T13:30:00Z");
        Instant startedAt = Instant.parse("2027-01-20T12:00:00Z");
        when(auctions.start(eq(PUBLIC_ID), eq(42L))).thenReturn(new AuctionResponse(
                PUBLIC_ID, "CPL", AuctionStatus.LIVE,
                100_000L, 4, 5, 1_000L, 500L, List.of(), 1L, startedAt, startedAt, true,
                new AuctionTiming.Live(start, startedAt), null, null, true));

        for (boolean withBody : new boolean[] {false, true}) {
            var request = post("/api/v1/auctions/" + PUBLIC_ID + "/start").with(auctioneer("42"));
            if (withBody) {
                request = request.contentType(TEXT_PLAIN).content("ignored");
            }
            mvc.perform(request)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("LIVE"))
                    .andExpect(jsonPath("$.version").value(1))
                    .andExpect(jsonPath("$.startedEarly").value(true))
                    .andExpect(jsonPath("$.timing.scheduledStartAt").value("2027-01-20T13:30:00Z"))
                    .andExpect(jsonPath("$.timing.startedAt").value("2027-01-20T12:00:00Z"))
                    .andExpect(jsonPath("$.timing.delayed").doesNotExist())
                    .andExpect(jsonPath("$.startReadiness").doesNotExist())
                    .andExpect(jsonPath("$.actionItems").doesNotExist());
        }
    }

    @Test
    void startPreconditionsProblemCarriesViolationsWithNullSuggestionsButNoDetail() throws Exception {
        when(auctions.start(eq(PUBLIC_ID), eq(42L))).thenThrow(new ApiException(HttpStatus.CONFLICT,
                "START_PRECONDITIONS_NOT_MET", "Auction can't be started: 1 team owner(s) have not accepted")
                .withProperty("violations", List.of(
                        new StartViolation.TeamOwnersNotAccepted(1, 0),
                        new StartViolation.NotEnoughPlayers(3, 12, 14, 2, 2, null, null))));

        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/start").with(auctioneer("42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("START_PRECONDITIONS_NOT_MET"))
                .andExpect(jsonPath("$.detail").value("Auction can't be started: 1 team owner(s) have not accepted"))
                .andExpect(jsonPath("$.violations.length()").value(2))
                .andExpect(jsonPath("$.violations[0].code").value("TEAM_OWNERS_NOT_ACCEPTED"))
                .andExpect(jsonPath("$.violations[0].pending").value(1))
                .andExpect(jsonPath("$.violations[0].rejected").value(0))
                .andExpect(jsonPath("$.violations[0].detail").doesNotExist())
                .andExpect(jsonPath("$.violations[1].code").value("NOT_ENOUGH_PLAYERS"))
                .andExpect(jsonPath("$.violations[1].teams").value(3))
                .andExpect(jsonPath("$.violations[1].players").value(12))
                .andExpect(jsonPath("$.violations[1].requiredPlayers").value(14))
                .andExpect(jsonPath("$.violations[1].playersToAdd").value(2))
                .andExpect(jsonPath("$.violations[1].suggestedMinPlayersPerTeam").value(2))
                .andExpect(jsonPath("$.violations[1].suggestedMaxPlayersPerTeam").value(nullValue()))
                .andExpect(jsonPath("$.violations[1].suggestedMinAndMaxPlayersPerTeam").value(nullValue()))
                .andExpect(jsonPath("$.violations[1].detail").doesNotExist());
    }

    @Test
    void startNeedsAValidTokenWithTheAuctioneerRole() throws Exception {
        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/start"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/start")
                        .with(jwt().jwt(j -> j.subject("42"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        verifyNoInteractions(auctions);
    }

    @Test
    void completeReturnsCompletedAuctionAndIgnoresAnyBodyOrContentType() throws Exception {
        Instant scheduled = Instant.parse("2027-01-20T13:30:00Z");
        Instant startedAt = Instant.parse("2027-01-20T12:00:00Z");
        Instant completedAt = Instant.parse("2027-01-20T16:05:00Z");
        when(auctions.complete(eq(PUBLIC_ID), eq(42L))).thenReturn(new AuctionResponse(
                PUBLIC_ID, "CPL", AuctionStatus.COMPLETED,
                100_000L, 4, 5, 1_000L, 500L, List.of(), 2L, startedAt, completedAt, true,
                new AuctionTiming.Completed(scheduled, startedAt, completedAt), null, null, null));

        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/complete").with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.canManage").value(true))
                .andExpect(jsonPath("$.timing.scheduledStartAt").value("2027-01-20T13:30:00Z"))
                .andExpect(jsonPath("$.timing.startedAt").value("2027-01-20T12:00:00Z"))
                .andExpect(jsonPath("$.timing.completedAt").value("2027-01-20T16:05:00Z"))
                .andExpect(jsonPath("$.timing.serverTime").doesNotExist())
                .andExpect(jsonPath("$.timing.delayed").doesNotExist())
                .andExpect(jsonPath("$.timing.delaySeconds").doesNotExist())
                .andExpect(jsonPath("$.startReadiness").doesNotExist())
                .andExpect(jsonPath("$.actionItems").doesNotExist())
                .andExpect(jsonPath("$.startedEarly").doesNotExist());

        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/complete")
                        .contentType(APPLICATION_JSON)
                        .content("{\"status\":\"DRAFT\"}")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/complete")
                        .contentType(TEXT_PLAIN)
                        .content("ignored")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void completeNeedsAValidTokenWithTheAuctioneerRoleAndRendersConflictErrors() throws Exception {
        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/complete"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/complete")
                        .with(jwt().jwt(j -> j.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_VIEWER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        verifyNoInteractions(auctions);

        when(auctions.complete(eq(PUBLIC_ID), eq(42L))).thenThrow(
                new ApiException(HttpStatus.CONFLICT, "BIDDING_IN_PROGRESS",
                        "Cannot complete auction while a player is in bidding."));
        mvc.perform(post("/api/v1/auctions/" + PUBLIC_ID + "/complete").with(auctioneer("42")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BIDDING_IN_PROGRESS"));
    }

    private static RequestPostProcessor auctioneer(String sub) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }
}
