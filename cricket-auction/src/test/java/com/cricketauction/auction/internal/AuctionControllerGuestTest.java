package com.cricketauction.auction.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

/** FEAT-029 BR-3: a guest token (claim guest = true) creates through the guest limit. */
@WebMvcTest(AuctionController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class AuctionControllerGuestTest {

    private static final String PUBLIC_ID = "gUest5fG7hJ9";
    private static final String VALID_CREATE_JSON = """
            {
              "name": "Guest League",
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
    void aGuestCreatesThroughTheGuestLimit() throws Exception {
        when(auctions.createAsGuest(eq(41L), any())).thenReturn(response());

        mvc.perform(post("/api/v1/auctions").contentType(APPLICATION_JSON).content(VALID_CREATE_JSON)
                        .with(guest("41")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(PUBLIC_ID));
        verify(auctions, never()).create(anyLong(), any());
    }

    @Test
    void aGuestWithAnOpenAuctionGets409GuestAuctionLimit() throws Exception {
        when(auctions.createAsGuest(eq(41L), any())).thenThrow(new ApiException(HttpStatus.CONFLICT,
                "GUEST_AUCTION_LIMIT", "A guest can have one auction at a time."));

        mvc.perform(post("/api/v1/auctions").contentType(APPLICATION_JSON).content(VALID_CREATE_JSON)
                        .with(guest("41")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GUEST_AUCTION_LIMIT"));
    }

    @Test
    void aRegisteredAuctioneerDoesNotGoThroughTheGuestLimit() throws Exception {
        when(auctions.create(eq(7L), any())).thenReturn(response());

        mvc.perform(post("/api/v1/auctions").contentType(APPLICATION_JSON).content(VALID_CREATE_JSON)
                .with(jwt().jwt(j -> j.subject("7").claim("guest", false))
                        .authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"))))
                .andExpect(status().isCreated());
        verify(auctions).create(eq(7L), any());
        verify(auctions, never()).createAsGuest(anyLong(), any());
    }

    private static AuctionResponse response() {
        Instant now = Instant.parse("2026-12-18T10:00:00Z");
        return new AuctionResponse(PUBLIC_ID, "Guest League", AuctionStatus.DRAFT,
                100_000L, 11, 15, 1_000L, 500L, List.of(), 0L, now, now, true,
                new AuctionTiming.Draft(Instant.parse("2027-01-20T13:30:00Z"), now, false, 0L), null, null, null);
    }

    private static RequestPostProcessor guest(String sub) {
        return jwt().jwt(j -> j.subject(sub).claim("guest", true))
                .authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }
}
