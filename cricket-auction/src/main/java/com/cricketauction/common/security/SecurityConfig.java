package com.cricketauction.common.security;

import com.cricketauction.common.logging.FinalLog;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Base64;
import java.util.stream.Collectors;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stateless JWT security. The OTP auth endpoints (register, login, verify, refresh), the guest session
 * (ADR-0026), health, metrics and API
 * docs are public; everything else needs {@code Authorization: Bearer <jwt>}. Roles come from the
 * token's {@code roles} claim and are checked with {@code @PreAuthorize}.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfig {

    static final String ROLES_CLAIM = "roles";

    private static final java.util.Set<String> PUBLIC_AUTH_PATHS = java.util.Set.of(
            "/api/v1/auth/register", "/api/v1/auth/register/verify", "/api/v1/auth/login",
            "/api/v1/auth/login/verify", "/api/v1/auth/refresh", "/api/v1/auth/guest");

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JsonMapper jsonMapper) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/register/verify",
                        "/api/v1/auth/login", "/api/v1/auth/login/verify", "/api/v1/auth/refresh",
                        "/api/v1/auth/guest").permitAll()
                // Bulk upload and job reads are owner-only and need AUCTIONEER; must precede the public player
                // GET matcher (ADR-0017, FEAT-005 BR-1).
                .requestMatchers(HttpMethod.GET, "/api/v1/auctions/*/players/bulk",
                        "/api/v1/auctions/*/players/bulk/**").hasRole("AUCTIONEER")
                .requestMatchers(HttpMethod.POST, "/api/v1/auctions/*/players/bulk").hasRole("AUCTIONEER")
                // Public read-only auction views (ADR-0017, ADR-0022). A bad token still yields 401.
                .requestMatchers(HttpMethod.GET,
                        "/api/v1/auctions/*",
                        "/api/v1/auctions/*/image",
                        "/api/v1/auctions/*/teams",
                        "/api/v1/auctions/*/teams/**",
                        "/api/v1/auctions/*/players",
                        "/api/v1/auctions/*/players/**",
                        "/api/v1/auctions/*/live",
                        "/api/v1/auctions/*/live/state",
                        "/api/v1/auctions/*/results/**").permitAll()
                // Auction management, team/player/lot writes and participation list require AUCTIONEER before body/media checks (FEAT-002 BR-18, FEAT-003 BR-14, FEAT-004, FEAT-007 BR-5/BR-10, FEAT-017 BR-1, FEAT-023 BR-1/BR-6).
                .requestMatchers(HttpMethod.POST, "/api/v1/auctions", "/api/v1/auctions/*/teams",
                        "/api/v1/auctions/*/teams/*/accept", "/api/v1/auctions/*/teams/*/reject",
                        "/api/v1/auctions/*/players", "/api/v1/auctions/*/teams/*/retained",
                        "/api/v1/auctions/*/lots", "/api/v1/auctions/*/lots/current/unsold",
                        "/api/v1/auctions/*/lots/current/bids", "/api/v1/auctions/*/lots/current/sold").hasRole("AUCTIONEER")
                .requestMatchers(HttpMethod.GET, "/api/v1/auctions").hasRole("AUCTIONEER")
                .requestMatchers(HttpMethod.PUT, "/api/v1/auctions/*", "/api/v1/auctions/*/teams/*",
                        "/api/v1/auctions/*/teams/*/logo", "/api/v1/auctions/*/image",
                        "/api/v1/auctions/*/players/*", "/api/v1/auctions/*/players/*/photo",
                        "/api/v1/auctions/*/teams/*/retained/*").hasRole("AUCTIONEER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/auctions/*", "/api/v1/auctions/*/teams/*",
                        "/api/v1/auctions/*/players/*", "/api/v1/auctions/*/teams/*/retained/*").hasRole("AUCTIONEER")
                .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .requestMatchers("/error").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(rs -> rs
                .bearerTokenResolver(bearerTokenResolver())
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                .authenticationEntryPoint((request, response, e) -> {
                    FinalLog.event("auth", "rejected", e.getClass().getSimpleName());
                    FinalLog.error(e, "UNAUTHENTICATED");
                    writeProblem(response, jsonMapper, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
                            "A valid bearer token is required.");
                })
                .accessDeniedHandler((request, response, e) -> {
                    FinalLog.error(e, "FORBIDDEN");
                    writeProblem(response, jsonMapper, HttpStatus.FORBIDDEN, "FORBIDDEN",
                            "You are not allowed to do this.");
                }))
            .addFilterAfter(new RecordAuthenticatedUserFilter(), BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    /** The public auth endpoints never read Authorization, so a bad token there is ignored (FEAT-001 BR-23). */
    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        return request -> isPublicAuthRequest(request) ? null : delegate.resolve(request);
    }

    private static boolean isPublicAuthRequest(HttpServletRequest request) {
        return "POST".equals(request.getMethod()) && PUBLIC_AUTH_PATHS.contains(request.getRequestURI());
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties properties, ObjectProvider<ActiveGuestCheck> guests) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(secretKey(properties))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        // createDefaultWithIssuer, but with the configurable clock skew (lead decision 2026-12-12)
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
                new JwtClaimValidator<>(JwtClaimNames.ISS, properties.issuer()::equals),
                new JwtTimestampValidator(properties.clockSkew()),
                new ActiveGuestValidator(guests));
        decoder.setJwtValidator(validator);
        return decoder;
    }

    /**
     * A guest access token is accepted only while its user is still a guest (FEAT-030 AC-2, BR-5): once the guest
     * registered (same user id, now registered) or was merged into an existing account (user deleted), the old
     * guest token is rejected. Registered tokens are not checked, so they cost no database read.
     */
    static final class ActiveGuestValidator implements OAuth2TokenValidator<Jwt> {

        private static final OAuth2Error ENDED = new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN,
                "The guest session has ended.", null);

        private final ObjectProvider<ActiveGuestCheck> guests;

        ActiveGuestValidator(ObjectProvider<ActiveGuestCheck> guests) {
            this.guests = guests;
        }

        @Override
        public OAuth2TokenValidatorResult validate(Jwt jwt) {
            if (!TokenClaims.isGuest(jwt)) {
                return OAuth2TokenValidatorResult.success();
            }
            ActiveGuestCheck check = guests.getIfAvailable();
            if (check == null) {
                return OAuth2TokenValidatorResult.success();
            }
            long userId;
            try {
                userId = Long.parseLong(jwt.getSubject());
            } catch (NumberFormatException e) {
                return OAuth2TokenValidatorResult.failure(ENDED);
            }
            return check.isActiveGuest(userId) ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(ENDED);
        }
    }

    /** Used by the auth module to issue access tokens. */
    @Bean
    JwtEncoder jwtEncoder(JwtProperties properties) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(secretKey(properties)));
    }

    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(ROLES_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    private static SecretKey secretKey(JwtProperties properties) {
        if (properties.secret() == null || properties.secret().isBlank()) {
            throw new IllegalStateException("app.security.jwt.secret (env APP_JWT_SECRET) is not set");
        }
        byte[] key = Base64.getDecoder().decode(properties.secret());
        if (key.length < 32) {
            throw new IllegalStateException("app.security.jwt.secret must be at least 32 bytes (Base64-encoded)");
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    private static void writeProblem(HttpServletResponse response, JsonMapper jsonMapper, HttpStatus status,
                                     String errorCode, String detail) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("errorCode", errorCode);
        if (FinalLog.current() != null) {
            problem.setProperty("requestId", FinalLog.current().requestId());
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        jsonMapper.writeValue(response.getOutputStream(), problem);
    }

    /** Records the authenticated user and role in the request's final_log. */
    static final class RecordAuthenticatedUserFilter extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
                String roles = auth.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .filter(a -> a.startsWith("ROLE_"))
                        .map(a -> a.substring(5))
                        .collect(Collectors.joining(","));
                FinalLog.user(auth.getName(), roles);
                FinalLog.event("auth", "authenticated");
            } else if (request.getHeader("Authorization") == null) {
                FinalLog.event("auth", "anonymous");
            }
            chain.doFilter(request, response);
        }
    }
}
