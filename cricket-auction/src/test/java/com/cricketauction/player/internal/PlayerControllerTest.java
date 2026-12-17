package com.cricketauction.player.internal;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.GlobalExceptionHandler;
import com.cricketauction.media.StoredBlob;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(PlayerController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class PlayerControllerTest {

    private static final String AUCTION_ID = "aB3dE5fG7hJ9";
    private static final String BASE = "/api/v1/auctions/" + AUCTION_ID + "/players";
    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
    private static final String VALID_JSON = """
            {
              "firstName": "Rohit",
              "lastName": "Sharma",
              "role": "BATSMAN",
              "phone": "9876543210",
              "basePrice": 2000
            }
            """;

    @Autowired
    MockMvc mvc;

    @MockitoBean
    PlayerService players;

    @Test
    void writeEndpointsRequireRoleAuctioneerBeforeMediaTypeAndBodyChecks() throws Exception {
        RequestPostProcessor viewer = jwt().jwt(j -> j.subject("42"))
                .authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));

        mvc.perform(post(BASE).contentType(TEXT_PLAIN).content("hi").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(put(BASE + "/11").contentType(TEXT_PLAIN).content("hi").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(delete(BASE + "/11").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(put(BASE + "/11/photo").contentType(APPLICATION_JSON).content("{}").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(post(BASE + "/11/make-available").contentType(TEXT_PLAIN).content("{bad").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        verifyNoInteractions(players);
    }

    @Test
    void writeEndpointsRejectAnonymousWith401() throws Exception {
        mvc.perform(post(BASE).contentType(APPLICATION_JSON).content(VALID_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(delete(BASE + "/11"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(post(BASE + "/11/make-available"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
    }

    @Test
    void makeAvailableIgnoresBodyAndContentTypeAndPassesRawPlayerId() throws Exception {
        PlayerResponse.Owner response = new PlayerResponse.Owner(
                11L, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, "9876543210", 2_000L,
                PlayerStatus.AVAILABLE, null, null, null, null, 2L, NOW, NOW);
        when(players.makeAvailable(AUCTION_ID, "11", 42L)).thenReturn(response);

        mvc.perform(post(BASE + "/11/make-available").with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(11))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.phone").value("9876543210"));

        mvc.perform(post(BASE + "/11/make-available")
                        .contentType(TEXT_PLAIN).content("ignored body")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"));

        mvc.perform(post(BASE + "/11/make-available")
                        .contentType(APPLICATION_JSON).content("{not-json")
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"));

        when(players.makeAvailable(AUCTION_ID, "abc", 42L))
                .thenThrow(new com.cricketauction.common.web.ApiException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "PLAYER_NOT_FOUND", "Player not found."));
        mvc.perform(post(BASE + "/abc/make-available").with(auctioneer("42")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));
    }

    @Test
    void createReturns201WithLocationHeaderAndOwnerPhone() throws Exception {
        when(players.create(eq(AUCTION_ID), eq(42L), any())).thenReturn(new PlayerResponse.Owner(
                11L, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, null, 2_000L,
                PlayerStatus.AVAILABLE, null, null, null, null, 0L, NOW, NOW));

        mvc.perform(post(BASE).contentType(APPLICATION_JSON).content(VALID_JSON).with(auctioneer("42")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", BASE + "/11"))
                .andExpect(jsonPath("$.id").value(11))
                .andExpect(jsonPath("$.phone").value((Object) null))
                .andExpect(jsonPath("$.status").value("AVAILABLE"));
    }

    @Test
    void publicGetOmitsPhoneKeyCompletely() throws Exception {
        when(players.get(eq(AUCTION_ID), eq("11"), isNull())).thenReturn(new PlayerResponse.Public(
                11L, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, 2_000L,
                PlayerStatus.AVAILABLE, null, null, null, null, 0L, NOW, NOW));

        mvc.perform(get(BASE + "/11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(11))
                .andExpect(jsonPath("$.phone").doesNotExist());
    }

    @Test
    void soldPlayerShowsSoldPriceTeamAndTimeAndOtherPlayersLeaveTheKeysOut() throws Exception {
        when(players.get(eq(AUCTION_ID), eq("11"), isNull())).thenReturn(new PlayerResponse.Public(
                11L, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, 2_000L,
                PlayerStatus.SOLD, null, 7_500L, 5L, NOW, 3L, NOW, NOW));
        when(players.get(eq(AUCTION_ID), eq("12"), isNull())).thenReturn(new PlayerResponse.Public(
                12L, AUCTION_ID, "Virat", null, PlayerRole.BATSMAN, 2_000L,
                PlayerStatus.AVAILABLE, null, null, null, null, 0L, NOW, NOW));

        mvc.perform(get(BASE + "/11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.soldPrice").value(7_500))
                .andExpect(jsonPath("$.soldTeamId").value(5))
                .andExpect(jsonPath("$.soldAt").exists());

        mvc.perform(get(BASE + "/12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.soldPrice").doesNotExist())
                .andExpect(jsonPath("$.soldTeamId").doesNotExist())
                .andExpect(jsonPath("$.soldAt").doesNotExist());
    }

    @Test
    void unreadableBodiesReturn400WithoutFieldErrorsAndBadContentTypeReturns415() throws Exception {
        for (String badBody : List.of("", "null", "[]", "\"str\"", "{bad")) {
            mvc.perform(post(BASE).contentType(APPLICATION_JSON).content(badBody).with(auctioneer("42")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        mvc.perform(post(BASE).contentType(TEXT_PLAIN).content(VALID_JSON).with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void photoUploadAndDownloadRulesIncluding405OnDelete() throws Exception {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};
        when(players.uploadPhoto(eq(AUCTION_ID), eq("11"), eq(42L), any())).thenReturn(new PlayerResponse.Owner(
                11L, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, null, 2_000L,
                PlayerStatus.AVAILABLE, BASE + "/11/photo", null, null, null, 0L, NOW, NOW));

        mvc.perform(multipart(BASE + "/11/photo")
                        .file(new MockMultipartFile("file", "p.jpg", "image/jpeg", jpeg))
                        .with(req -> {
                            req.setMethod("PUT");
                            return req;
                        })
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.photoUrl").value(BASE + "/11/photo"));

        // Missing file part -> 400 VALIDATION_FAILED field=file
        mvc.perform(multipart(BASE + "/11/photo")
                        .with(req -> {
                            req.setMethod("PUT");
                            return req;
                        })
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("file"));

        // JSON body to photo -> 415
        mvc.perform(put(BASE + "/11/photo").contentType(APPLICATION_JSON).content("{}").with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));

        // Public photo GET
        when(players.getPhoto(AUCTION_ID, "11")).thenReturn(new StoredBlob("image/jpeg", jpeg));
        mvc.perform(get(BASE + "/11/photo"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(content().bytes(jpeg));

        // DELETE photo -> 405
        mvc.perform(delete(BASE + "/11/photo").with(auctioneer("42")))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));

        verify(players).getPhoto(AUCTION_ID, "11");
    }

    private static RequestPostProcessor auctioneer(String sub) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }
}
