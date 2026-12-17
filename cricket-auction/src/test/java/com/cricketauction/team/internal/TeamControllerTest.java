package com.cricketauction.team.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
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
import com.cricketauction.common.web.ApiException;
import com.cricketauction.common.web.GlobalExceptionHandler;
import com.cricketauction.media.StoredBlob;
import com.cricketauction.team.OwnerStatus;
import com.cricketauction.team.TeamPurse;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(TeamController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class TeamControllerTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final String BASE = "/api/v1/auctions/" + PUBLIC_ID + "/teams";
    private static final String VALID_CREATE_JSON = """
            {
              "name": "Hyderabad Hawks",
              "ownerPhone": "9876543210"
            }
            """;

    @Autowired
    MockMvc mvc;

    @MockitoBean
    TeamService teams;

    @Test
    void writeEndpointsRequireRoleAuctioneerBeforeMediaTypeOrBody() throws Exception {
        RequestPostProcessor viewer = jwt().jwt(j -> j.subject("42"))
                .authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));

        mvc.perform(post(BASE).contentType(TEXT_PLAIN).content("hi").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(put(BASE + "/7").contentType(TEXT_PLAIN).content("hi").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(delete(BASE + "/7").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(put(BASE + "/7/logo").contentType(APPLICATION_JSON).content("{}").with(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        verifyNoInteractions(teams);
    }

    @Test
    void writeEndpointsRejectAnonymousWith401() throws Exception {
        mvc.perform(post(BASE).contentType(APPLICATION_JSON).content(VALID_CREATE_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(put(BASE + "/7").contentType(APPLICATION_JSON)
                        .content("{\"name\":\"Hawks\",\"ownerPhone\":\"9876543210\",\"version\":0}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(delete(BASE + "/7"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(put(BASE + "/7/logo").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        verifyNoInteractions(teams);
    }

    @Test
    void createReturns201WithLocationAndExpectedBody() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        when(teams.create(eq(PUBLIC_ID), eq(42L), any())).thenReturn(new TeamResponse(
                7L, PUBLIC_ID, "Hyderabad Hawks",
                new TeamResponse.OwnerResponse("Ravi Kumar", OwnerStatus.PENDING, "98******10"),
                null, null, 0L, now, now));

        mvc.perform(post(BASE)
                        .contentType(APPLICATION_JSON)
                        .content(VALID_CREATE_JSON)
                        .with(auctioneer("42")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", BASE + "/7"))
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.auctionId").value(PUBLIC_ID))
                .andExpect(jsonPath("$.owner.name").value("Ravi Kumar"))
                .andExpect(jsonPath("$.owner.status").value("PENDING"))
                .andExpect(jsonPath("$.owner.phoneMasked").value("98******10"))
                .andExpect(jsonPath("$.logoUrl").isEmpty())
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void unreadableAndNonObjectBodiesReturn400WithoutFieldErrorsAndBadMediaTypeReturns415() throws Exception {
        for (String badBody : List.of("", "null", "[]", "\"str\"", "{bad")) {
            mvc.perform(post(BASE)
                            .contentType(APPLICATION_JSON)
                            .content(badBody)
                            .with(auctioneer("42")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors").doesNotExist());
        }

        mvc.perform(post(BASE)
                        .contentType(TEXT_PLAIN)
                        .content(VALID_CREATE_JSON)
                        .with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void publicGetsAllowAnonymousAndOmitPhoneMaskedKeyWhenNull() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        TeamResponse publicTeam = new TeamResponse(
                7L, PUBLIC_ID, "Hyderabad Hawks",
                new TeamResponse.OwnerResponse("Ravi Kumar", OwnerStatus.PENDING, null),
                null, null, 0L, now, now);
        when(teams.list(eq(PUBLIC_ID), isNull())).thenReturn(List.of(publicTeam));
        when(teams.get(eq(PUBLIC_ID), eq("abc"), isNull())).thenReturn(publicTeam);

        mvc.perform(get(BASE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(7))
                .andExpect(jsonPath("$[0].owner.name").value("Ravi Kumar"))
                .andExpect(jsonPath("$[0].owner.phoneMasked").doesNotExist())
                .andExpect(jsonPath("$[0].purse").doesNotExist());

        mvc.perform(get(BASE + "/abc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner.phoneMasked").doesNotExist())
                .andExpect(jsonPath("$.purse").doesNotExist());

        verify(teams).list(PUBLIC_ID, null);
        verify(teams).get(PUBLIC_ID, "abc", null);
    }

    @Test
    void deleteReturns204() throws Exception {
        mvc.perform(delete(BASE + "/7").with(auctioneer("42")))
                .andExpect(status().isNoContent());

        verify(teams).delete(PUBLIC_ID, "7", 42L);
    }

    @Test
    void acceptAndRejectRequireTokenAndRoleAuctioneer() throws Exception {
        RequestPostProcessor viewer = jwt().jwt(j -> j.subject("201"))
                .authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));

        for (String action : List.of("/7/accept", "/7/reject")) {
            mvc.perform(post(BASE + action))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
            mvc.perform(post(BASE + action).with(viewer))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        }
        verifyNoInteractions(teams);
    }

    @Test
    void acceptIgnoresAnyBodyAndPassesCallerAndAnswer() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        when(teams.respond(PUBLIC_ID, "7", 201L, OwnerStatus.ACCEPTED)).thenReturn(new TeamResponse(
                7L, PUBLIC_ID, "Hyderabad Hawks",
                new TeamResponse.OwnerResponse("Ravi Kumar", OwnerStatus.ACCEPTED, "98******10"),
                null, null, 1L, now, now));

        mvc.perform(post(BASE + "/7/accept").contentType(APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\"}")
                        .with(auctioneer("201")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.owner.phoneMasked").value("98******10"))
                .andExpect(jsonPath("$.version").value(1));

        mvc.perform(post(BASE + "/7/accept").with(auctioneer("201")))
                .andExpect(status().isOk());

        verify(teams, times(2)).respond(PUBLIC_ID, "7", 201L, OwnerStatus.ACCEPTED);
    }

    @Test
    void rejectPassesRejectedAndRendersServiceErrors() throws Exception {
        when(teams.respond(PUBLIC_ID, "7", 202L, OwnerStatus.REJECTED)).thenThrow(
                new ApiException(HttpStatus.FORBIDDEN, "NOT_TEAM_OWNER", "Not your team."));

        mvc.perform(post(BASE + "/7/reject").with(auctioneer("202")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("NOT_TEAM_OWNER"));
    }

    @Test
    void logoUploadDownloadAndMethodNotAllowedRules() throws Exception {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        when(teams.uploadLogo(eq(PUBLIC_ID), eq("7"), eq(42L), any())).thenReturn(new TeamResponse(
                7L, PUBLIC_ID, "Hyderabad Hawks",
                new TeamResponse.OwnerResponse("Ravi Kumar", OwnerStatus.ACCEPTED, "98******10"),
                BASE + "/7/logo", null, 0L, now, now));

        mvc.perform(multipart(BASE + "/7/logo")
                        .file(new MockMultipartFile("file", "logo.jpg", "image/jpeg", jpeg))
                        .with(req -> {
                            req.setMethod("PUT");
                            return req;
                        })
                        .with(auctioneer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.logoUrl").value(BASE + "/7/logo"))
                .andExpect(jsonPath("$.version").value(0));

        // Missing file part -> 400 VALIDATION_FAILED field=file
        mvc.perform(multipart(BASE + "/7/logo")
                        .with(req -> {
                            req.setMethod("PUT");
                            return req;
                        })
                        .with(auctioneer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("file"));

        // Non-multipart -> 415
        mvc.perform(put(BASE + "/7/logo").contentType(APPLICATION_JSON).content("{}").with(auctioneer("42")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));

        // Public logo GET
        when(teams.getLogo(PUBLIC_ID, "7")).thenReturn(new StoredBlob("image/jpeg", jpeg));
        mvc.perform(get(BASE + "/7/logo"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(jpeg));

        // DELETE logo -> 405
        mvc.perform(delete(BASE + "/7/logo").with(auctioneer("42")))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));

        verify(teams).getLogo(PUBLIC_ID, "7");
    }

    @Test
    void liveOrCompletedGetsSerializePurseWithoutMaxBidOrCanBid() throws Exception {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        TeamResponse liveTeam = new TeamResponse(
                7L, PUBLIC_ID, "Hyderabad Hawks",
                new TeamResponse.OwnerResponse("Ravi Kumar", OwnerStatus.ACCEPTED, null),
                null,
                new TeamPurse(100_000L, 15_000L, 85_000L, 1, 3),
                1L, now, now);
        when(teams.list(eq(PUBLIC_ID), isNull())).thenReturn(List.of(liveTeam));
        when(teams.get(eq(PUBLIC_ID), eq("7"), isNull())).thenReturn(liveTeam);

        mvc.perform(get(BASE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].purse.budget").value(100_000))
                .andExpect(jsonPath("$[0].purse.spent").value(15_000))
                .andExpect(jsonPath("$[0].purse.remaining").value(85_000))
                .andExpect(jsonPath("$[0].purse.squadSize").value(1))
                .andExpect(jsonPath("$[0].purse.maxPlayers").value(3))
                .andExpect(jsonPath("$[0].purse.maxBid").doesNotExist())
                .andExpect(jsonPath("$[0].purse.canBid").doesNotExist());

        mvc.perform(get(BASE + "/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purse.budget").value(100_000))
                .andExpect(jsonPath("$.purse.spent").value(15_000))
                .andExpect(jsonPath("$.purse.remaining").value(85_000))
                .andExpect(jsonPath("$.purse.squadSize").value(1))
                .andExpect(jsonPath("$.purse.maxPlayers").value(3))
                .andExpect(jsonPath("$.purse.maxBid").doesNotExist())
                .andExpect(jsonPath("$.purse.canBid").doesNotExist());
    }

    private static RequestPostProcessor auctioneer(String sub) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_AUCTIONEER"));
    }
}
