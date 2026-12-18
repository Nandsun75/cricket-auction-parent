package com.cricketauction.auth.internal;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** FEAT-029 BR-5 / AC-7: {@code GET /me} for a guest and a registered user. */
@WebMvcTest(MeController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class MeControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    GuestService guests;

    @Test
    void aGuestSeesGuestTrueAndAnExplicitNullPhone() throws Exception {
        when(guests.me(41L)).thenReturn(new MeResponse(41L, "Ravi", null, null, true));

        mvc.perform(get("/api/v1/me").with(jwt().jwt(j -> j.subject("41").claim("guest", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(41))
                .andExpect(jsonPath("$.guest").value(true))
                .andExpect(jsonPath("$.phone").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.firstName").value("Ravi"));
    }

    @Test
    void aRegisteredUserSeesGuestFalseAndTheirPhone() throws Exception {
        when(guests.me(7L)).thenReturn(new MeResponse(7L, "Asha", "Rao", "+919876543210", false));

        mvc.perform(get("/api/v1/me").with(jwt().jwt(j -> j.subject("7"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.guest").value(false))
                .andExpect(jsonPath("$.phone").value("+919876543210"));
    }

    @Test
    void withoutATokenItIs401() throws Exception {
        mvc.perform(get("/api/v1/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
    }
}
