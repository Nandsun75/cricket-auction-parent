package com.cricketauction.auth.internal;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own account (FEAT-029 BR-5): any valid bearer token, registered or guest. */
@RestController
@RequestMapping("/api/v1/me")
class MeController {

    private final GuestService guests;

    MeController(GuestService guests) {
        this.guests = guests;
    }

    @GetMapping
    @Operation(summary = "The signed-in user's own account",
            description = "{ id, firstName, lastName, phone, guest }. phone is the user's own E.164 number, and null "
                    + "for a guest (guest = true).")
    MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        return guests.me(Long.parseLong(jwt.getSubject()));
    }
}
