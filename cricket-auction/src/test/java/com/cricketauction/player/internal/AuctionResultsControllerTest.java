package com.cricketauction.player.internal;

import static org.mockito.Mockito.verify;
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

@WebMvcTest(AuctionResultsController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class AuctionResultsControllerTest {

    private static final String AUCTION_ID = "aB3dE5fG7hJ9";
    private static final String BASE = "/api/v1/auctions/" + AUCTION_ID + "/results";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    AuctionResultsService results;

    @Test
    void endpointsArePublicAllowValidTokenAndRejectInvalidBearerTokenBeforePaging() throws Exception {
        ResultsPageResponse<MvpResultItem> mvpResp = new ResultsPageResponse<>(List.of(
                new MvpResultItem(1L, 12L, "Jasprit", "Bumrah", PlayerRole.BOWLER,
                        "/api/v1/auctions/" + AUCTION_ID + "/players/12/photo", 80_000L,
                        new SoldTeamItem(8L, "Mumbai Kings", null))),
                0, 20, 1L);
        when(results.mvp(AUCTION_ID, new PlayerValidator.PageQuery(0, 20))).thenReturn(mvpResp);

        ResultsPageResponse<PlayerResultItem> playersResp = new ResultsPageResponse<>(List.of(
                new PlayerResultItem(11L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, "SOLD", 50_000L,
                        new SoldTeamItem(7L, "Hyderabad Hawks",
                                "/api/v1/auctions/" + AUCTION_ID + "/teams/7/logo")),
                new PlayerResultItem(14L, "Sachin", null, PlayerRole.ALL_ROUNDER, null, "UNSOLD", null, null)),
                0, 20, 2L);
        when(results.players(AUCTION_ID, new PlayerValidator.PageQuery(0, 20))).thenReturn(playersResp);

        // Anonymous access
        mvc.perform(get(BASE + "/mvp"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].rank").value(1))
                .andExpect(jsonPath("$.items[0].playerId").value(12))
                .andExpect(jsonPath("$.items[0].firstName").value("Jasprit"))
                .andExpect(jsonPath("$.items[0].lastName").value("Bumrah"))
                .andExpect(jsonPath("$.items[0].role").value("BOWLER"))
                .andExpect(jsonPath("$.items[0].photoUrl")
                        .value("/api/v1/auctions/" + AUCTION_ID + "/players/12/photo"))
                .andExpect(jsonPath("$.items[0].soldPrice").value(80_000))
                .andExpect(jsonPath("$.items[0].soldTeam.id").value(8))
                .andExpect(jsonPath("$.items[0].soldTeam.name").value("Mumbai Kings"))
                .andExpect(jsonPath("$.items[0].soldTeam.logoUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[0].basePrice").doesNotExist())
                .andExpect(jsonPath("$.items[0].phone").doesNotExist());

        // Authenticated viewer access
        mvc.perform(get(BASE + "/players").with(jwt().jwt(j -> j.subject("99"))
                        .authorities(new SimpleGrantedAuthority("ROLE_VIEWER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].playerId").value(11))
                .andExpect(jsonPath("$.items[0].result").value("SOLD"))
                .andExpect(jsonPath("$.items[0].soldPrice").value(50_000))
                .andExpect(jsonPath("$.items[0].soldTeam.logoUrl")
                        .value("/api/v1/auctions/" + AUCTION_ID + "/teams/7/logo"))
                .andExpect(jsonPath("$.items[0].basePrice").doesNotExist())
                .andExpect(jsonPath("$.items[0].phone").doesNotExist())
                .andExpect(jsonPath("$.items[1].playerId").value(14))
                .andExpect(jsonPath("$.items[1].lastName").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].photoUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].result").value("UNSOLD"))
                .andExpect(jsonPath("$.items[1].soldPrice").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].soldTeam").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].basePrice").doesNotExist())
                .andExpect(jsonPath("$.items[1].phone").doesNotExist());

        // Malformed bearer token -> 401 before paging validation (BR-8)
        mvc.perform(get(BASE + "/mvp?page=-1&size=0").header("Authorization", "Bearer abc.def.ghi"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        mvc.perform(get(BASE + "/players?page=x").header("Authorization", "Bearer abc.def.ghi"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
    }

    @Test
    void validatesPagingBeforeCallingServiceAndPropagates404And409() throws Exception {
        for (String path : List.of("/mvp", "/players")) {
            mvc.perform(get(BASE + path + "?page=-1"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("page"));

            mvc.perform(get(BASE + path + "?page=x"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("page"));

            mvc.perform(get(BASE + path + "?size=0"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("size"));

            mvc.perform(get(BASE + path + "?size=101"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("size"));

            mvc.perform(get(BASE + path + "?size=x"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("size"));
        }
        verifyNoInteractions(results);

        when(results.mvp("ZZZZZZZZZZZZ", new PlayerValidator.PageQuery(0, 20)))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found."));
        mvc.perform(get("/api/v1/auctions/ZZZZZZZZZZZZ/results/mvp"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("AUCTION_NOT_FOUND"));

        when(results.players(AUCTION_ID, new PlayerValidator.PageQuery(1, 10)))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_COMPLETED",
                        "Results are available after the auction is completed."));
        mvc.perform(get(BASE + "/players?page=1&size=10"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("https://cricketauction.dev/problems/auction-not-completed"))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Results are available after the auction is completed."))
                .andExpect(jsonPath("$.errorCode").value("AUCTION_NOT_COMPLETED"));

        verify(results).players(AUCTION_ID, new PlayerValidator.PageQuery(1, 10));
    }
}
