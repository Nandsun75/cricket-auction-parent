package com.cricketauction.auction.internal;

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
import com.cricketauction.common.web.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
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
                new AuctionTiming.Draft(start, now, false, 0L)));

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
                .andExpect(jsonPath("$.city").doesNotExist());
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
                new AuctionTiming.Draft(start, now, false, 0L)));

        mvc.perform(get("/api/v1/auctions/" + PUBLIC_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canManage").value(false));

        verify(auctions).get(PUBLIC_ID, null);
    }

    @Test
    void deleteReturns204() throws Exception {
        mvc.perform(delete("/api/v1/auctions/" + PUBLIC_ID).with(auctioneer("42")))
                .andExpect(status().isNoContent());

        verify(auctions).delete(PUBLIC_ID, 42L);
    }

    private static RequestPostProcessor auctioneer(String sub) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }
}
