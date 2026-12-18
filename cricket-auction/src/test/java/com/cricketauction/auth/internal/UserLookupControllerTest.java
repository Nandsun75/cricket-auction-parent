package com.cricketauction.auth.internal;

import static org.hamcrest.Matchers.aMapWithSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cricketauction.common.security.JwtProperties;
import com.cricketauction.common.security.SecurityConfig;
import com.cricketauction.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(UserLookupController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(JwtProperties.class)
@ActiveProfiles("test")
class UserLookupControllerTest {

    private static final SimpleGrantedAuthority AUCTIONEER = new SimpleGrantedAuthority("ROLE_AUCTIONEER");
    private static final SimpleGrantedAuthority VIEWER = new SimpleGrantedAuthority("ROLE_VIEWER");

    @Autowired
    MockMvc mvc;

    @MockitoBean
    UserDirectoryService users;

    @MockitoBean
    GuestService guests;

    @Test
    void returns200WithOnlyFirstAndLastName() throws Exception {
        when(users.lookupByPhone("+919876500001")).thenReturn(new UserLookupResponse("Ravi", "Kumar"));

        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500001")
                        .with(jwt().authorities(AUCTIONEER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", aMapWithSize(2)))
                .andExpect(jsonPath("$.firstName").value("Ravi"))
                .andExpect(jsonPath("$.lastName").value("Kumar"));
    }

    @Test
    void returns200WithExplicitNullLastName() throws Exception {
        when(users.lookupByPhone("+919876500002")).thenReturn(new UserLookupResponse("Suresh", null));

        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500002")
                        .with(jwt().authorities(AUCTIONEER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", aMapWithSize(2)))
                .andExpect(jsonPath("$.firstName").value("Suresh"))
                .andExpect(jsonPath("$.lastName").value(nullValue()));
    }

    @Test
    void returns404PhoneNotRegisteredProblemDetail() throws Exception {
        when(users.lookupByPhone("+919876500099")).thenThrow(new ApiException(
                HttpStatus.NOT_FOUND, "PHONE_NOT_REGISTERED", "No registered user has this mobile number."));

        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500099")
                        .with(jwt().authorities(AUCTIONEER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("https://cricketauction.dev/problems/phone-not-registered"))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("No registered user has this mobile number."))
                .andExpect(jsonPath("$.errorCode").value("PHONE_NOT_REGISTERED"));
    }

    @Test
    void missingPhoneReturns400ValidationFailedOnPhoneField() throws Exception {
        mvc.perform(get("/api/v1/users/lookup").with(jwt().authorities(AUCTIONEER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("phone"));
        verifyNoInteractions(users);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "+919876500001", "98765 00001", "987650000", "98765000011",
            "5876500001", "0876500001", "abcdefghij"})
    void invalidPhoneReturns400ValidationFailedOnPhoneField(String badPhone) throws Exception {
        mvc.perform(get("/api/v1/users/lookup").param("phone", badPhone)
                        .with(jwt().authorities(AUCTIONEER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("phone"));
        verifyNoInteractions(users);
    }

    @Test
    void unauthenticatedRequestReturns401EvenWithInvalidOrMissingPhone() throws Exception {
        mvc.perform(get("/api/v1/users/lookup").param("phone", "abc"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));

        mvc.perform(get("/api/v1/users/lookup").header("Authorization", "Bearer abc.def.ghi"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
        verifyNoInteractions(users);
    }

    @Test
    void missingAuctioneerRoleReturns403BeforeValidation() throws Exception {
        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500001")
                        .with(jwt().authorities(VIEWER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        // BR-5 check order: 403 FORBIDDEN must run before 400 VALIDATION_FAILED (invalid or missing phone)
        mvc.perform(get("/api/v1/users/lookup").param("phone", "abc")
                        .with(jwt().authorities(VIEWER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

        mvc.perform(get("/api/v1/users/lookup")
                        .with(jwt()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        verifyNoInteractions(users);
    }

    // ------------------------------------------------------------- FEAT-029 BR-4: guest lookup limit

    @Test
    void aGuestLookupIsCountedBeforeTheLookupAndARegisteredOneIsNot() throws Exception {
        when(users.lookupByPhone("+919876500001")).thenReturn(new UserLookupResponse("Ravi", "Kumar"));

        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500001")
                        .with(jwt().jwt(j -> j.subject("41").claim("guest", true)).authorities(AUCTIONEER)))
                .andExpect(status().isOk());
        verify(guests).countGuestLookup(41L);

        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500001")
                        .with(jwt().jwt(j -> j.subject("7")).authorities(AUCTIONEER)))
                .andExpect(status().isOk());
        verify(guests, never()).countGuestLookup(7L);
    }

    @Test
    void aGuestOverTheDailyLimitGets429LookupRateLimitedWithoutALookup() throws Exception {
        doThrow(new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOOKUP_RATE_LIMITED", "Too many lookups today.")
                .withRetryAfter(3600)).when(guests).countGuestLookup(41L);

        mvc.perform(get("/api/v1/users/lookup").param("phone", "9876500001")
                        .with(jwt().jwt(j -> j.subject("41").claim("guest", true)).authorities(AUCTIONEER)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "3600"))
                .andExpect(jsonPath("$.errorCode").value("LOOKUP_RATE_LIMITED"));
        verifyNoInteractions(users);
    }

    @Test
    void anInvalidPhoneFromAGuestIsNotCounted() throws Exception {
        mvc.perform(get("/api/v1/users/lookup").param("phone", "abc")
                        .with(jwt().jwt(j -> j.subject("41").claim("guest", true)).authorities(AUCTIONEER)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(guests, users);
    }
}
