package com.cricketauction.bidding.internal;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.common.web.GlobalExceptionHandler;
import com.cricketauction.player.PlayerRole;
import java.time.Instant;
import java.util.List;
import org.hamcrest.Matchers;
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

/** Web layer of the FEAT-020 player card: public access, 401 for an invalid token, JSON shape, errors. */
@WebMvcTest(PlayerCardController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class PlayerCardControllerTest {

    private static final String AUCTION_ID = "aB3dE5fG7hJ9";
    private static final String BASE = "/api/v1/auctions/" + AUCTION_ID + "/results/players/";
    private static final Instant OPENED = Instant.parse("2026-12-20T13:45:00Z");

    @Autowired
    MockMvc mvc;

    @MockitoBean
    PlayerCardService cards;

    @Test
    void soldCardIsPublicAndRendersHistoryEntriesByTypeWithoutPhone() throws Exception {
        when(cards.card(AUCTION_ID, "41")).thenReturn(new PlayerCardResponse(
                41L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, null, 1_000L, "SOLD", 2_000L,
                new PlayerCardResponse.SoldTeam(8L, "Mumbai Kings", null), 2,
                List.of(
                        new PlayerCardResponse.LotOpened(OPENED, 1_000L),
                        new PlayerCardResponse.Bid(1, new PlayerCardResponse.BidTeam(7L, "Hyderabad Hawks"), 1_000L,
                                OPENED.plusSeconds(20)),
                        new PlayerCardResponse.Bid(2, new PlayerCardResponse.BidTeam(8L, "Mumbai Kings"), 2_000L,
                                OPENED.plusSeconds(41)))));

        mvc.perform(get(BASE + "41"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.playerId").value(41))
                .andExpect(jsonPath("$.firstName").value("Rohit"))
                .andExpect(jsonPath("$.lastName").value("Sharma"))
                .andExpect(jsonPath("$.role").value("BATSMAN"))
                .andExpect(jsonPath("$.photoUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.basePrice").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.openingPrice").value(1_000))
                .andExpect(jsonPath("$.result").value("SOLD"))
                .andExpect(jsonPath("$.soldPrice").value(2_000))
                .andExpect(jsonPath("$.soldTeam.id").value(8))
                .andExpect(jsonPath("$.soldTeam.name").value("Mumbai Kings"))
                .andExpect(jsonPath("$.soldTeam.logoUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.bidCount").value(2))
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.history.length()").value(3))
                .andExpect(jsonPath("$.history[0].type").value("LOT_OPENED"))
                .andExpect(jsonPath("$.history[0].at").value("2026-12-20T13:45:00Z"))
                .andExpect(jsonPath("$.history[0].amount").value(1_000))
                .andExpect(jsonPath("$.history[0].seq").doesNotExist())
                .andExpect(jsonPath("$.history[0].team").doesNotExist())
                .andExpect(jsonPath("$.history[1].type").value("BID"))
                .andExpect(jsonPath("$.history[1].seq").value(1))
                .andExpect(jsonPath("$.history[1].team.id").value(7))
                .andExpect(jsonPath("$.history[1].team.name").value("Hyderabad Hawks"))
                .andExpect(jsonPath("$.history[1].team.logoUrl").doesNotExist())
                .andExpect(jsonPath("$.history[1].amount").value(1_000))
                .andExpect(jsonPath("$.history[1].at").value("2026-12-20T13:45:20Z"))
                .andExpect(jsonPath("$.history[2].seq").value(2))
                .andExpect(jsonPath("$.history[2].team.id").value(8))
                .andExpect(jsonPath("$.history[2].amount").value(2_000));

        mvc.perform(get(BASE + "41").with(jwt().jwt(j -> j.subject("99"))
                        .authorities(new SimpleGrantedAuthority("ROLE_VIEWER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.playerId").value(41))
                .andExpect(jsonPath("$.phone").doesNotExist());
    }

    @Test
    void unsoldCardRendersNullSaleFieldsAndEmptyHistory() throws Exception {
        when(cards.card(AUCTION_ID, "42")).thenReturn(new PlayerCardResponse(
                42L, "Sachin", null, PlayerRole.ALL_ROUNDER,
                "/api/v1/auctions/" + AUCTION_ID + "/players/42/photo", 2_000L, 2_000L, "UNSOLD", null, null, 0,
                List.of()));

        mvc.perform(get(BASE + "42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("UNSOLD"))
                .andExpect(jsonPath("$.lastName").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.photoUrl").value("/api/v1/auctions/" + AUCTION_ID + "/players/42/photo"))
                .andExpect(jsonPath("$.basePrice").value(2_000))
                .andExpect(jsonPath("$.openingPrice").value(2_000))
                .andExpect(jsonPath("$.soldPrice").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.soldTeam").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.bidCount").value(0))
                .andExpect(jsonPath("$.history").isArray())
                .andExpect(jsonPath("$.history").isEmpty());
    }

    @Test
    void invalidBearerTokenIsRejectedBeforeTheService() throws Exception {
        mvc.perform(get(BASE + "abc").header("Authorization", "Bearer abc.def.ghi"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        mvc.perform(get("/api/v1/auctions/ZZZZZZZZZZZZ/results/players/41")
                        .header("Authorization", "Bearer abc.def.ghi"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        verifyNoInteractions(cards);
    }

    @Test
    void nonNumericPlayerIdReachesTheServiceAndServiceErrorsAreRendered() throws Exception {
        when(cards.card(AUCTION_ID, "abc"))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found."));
        mvc.perform(get(BASE + "abc"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));

        when(cards.card("ZZZZZZZZZZZZ", "41"))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found."));
        mvc.perform(get("/api/v1/auctions/ZZZZZZZZZZZZ/results/players/41"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("AUCTION_NOT_FOUND"));

        when(cards.card(AUCTION_ID, "43"))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_COMPLETED",
                        "Results are available after the auction is completed."));
        mvc.perform(get(BASE + "43"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("https://cricketauction.dev/problems/auction-not-completed"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.errorCode").value("AUCTION_NOT_COMPLETED"));
    }
}
