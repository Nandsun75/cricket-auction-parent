package com.cricketauction.auth.internal;

import com.cricketauction.auth.internal.OtpService.Verified;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Register with a mobile number and confirm it with an OTP (FEAT-001), log in (FEAT-011), refresh and
 * logout (FEAT-012), guest session (FEAT-029). All endpoints here are public except {@code /logout}.
 */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final OtpService otp;
    private final SessionService sessions;
    private final GuestService guests;

    AuthController(OtpService otp, SessionService sessions, GuestService guests) {
        this.otp = otp;
        this.sessions = sessions;
        this.guests = guests;
    }

    @PostMapping("/register")
    ResponseEntity<ChallengeResponse> register(@RequestBody RegisterRequest request, HttpServletRequest http) {
        var valid = InputValidator.registration(request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(otp.requestRegistration(valid, clientIp(http)));
    }

    @PostMapping("/register/verify")
    @Operation(summary = "Confirm a registration with the OTP and get tokens",
            description = "201 when a new user is created, 200 when the number was already registered. "
                    + "A new user is linked, after the registration commits, to every unlinked player with "
                    + "the same number in an auction of any status, COMPLETED included, so those auctions "
                    + "are already in the user's auction list (FEAT-021, FEAT-032). A linking failure never "
                    + "fails the registration.")
    ResponseEntity<SessionResponse> verify(@RequestBody VerifyRequest request) {
        Verified verified = otp.verifyRegistration(InputValidator.verification(request));
        return ResponseEntity.status(verified.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(verified.session());
    }

    @PostMapping("/login")
    ResponseEntity<ChallengeResponse> login(@RequestBody LoginRequest request, HttpServletRequest http) {
        var valid = InputValidator.login(request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(otp.requestLogin(valid, clientIp(http)));
    }

    @PostMapping("/login/verify")
    ResponseEntity<SessionResponse> loginVerify(@RequestBody VerifyRequest request) {
        return ResponseEntity.ok(otp.verifyLogin(InputValidator.verification(request)).session());
    }

    @PostMapping("/guest")
    @Operation(summary = "Start a guest auctioneer session without a phone number",
            description = "Public. Creates a guest user from a first name (last name optional) and returns a session "
                    + "like a verify, with guest = true; the access token carries the claim guest = true. At most "
                    + "app.auth.guest.max-per-ip-per-day (default 5) per client IP in 24 hours, else 429 "
                    + "GUEST_RATE_LIMITED with Retry-After. A guest owns at most one auction that is not COMPLETED "
                    + "and makes at most app.auth.guest.lookups-per-day (default 50) phone lookups a day "
                    + "(FEAT-029, ADR-0026).")
    ResponseEntity<GuestSessionResponse> guest(@RequestBody(required = false) GuestRequest request,
                                               HttpServletRequest http) {
        var valid = InputValidator.guest(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(guests.start(valid, clientIp(http)));
    }

    @PostMapping("/refresh")
    ResponseEntity<RefreshResponse> refresh(@RequestBody RefreshRequest request) {
        TokenService.Tokens issued = sessions.refresh(InputValidator.refreshToken(request));
        return ResponseEntity.ok(new RefreshResponse(issued.accessToken(), "Bearer", issued.expiresIn(),
                issued.refreshToken()));
    }

    /** First protected endpoint: the access token is checked by the security filter chain (BR-6/BR-7). */
    @PostMapping("/logout")
    ResponseEntity<Void> logout(@RequestBody RefreshRequest request, @AuthenticationPrincipal Jwt jwt) {
        sessions.logout(Long.parseLong(jwt.getSubject()), InputValidator.refreshToken(request));
        return ResponseEntity.noContent().build();
    }

    /** Tomcat's RemoteIpValve has already replaced the remote address with the real client IP (ADR-0016). */
    private static String clientIp(HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        int zone = ip.indexOf('%');
        return zone >= 0 ? ip.substring(0, zone) : ip;
    }
}
