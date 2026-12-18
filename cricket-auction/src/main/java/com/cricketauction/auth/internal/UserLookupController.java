package com.cricketauction.auth.internal;

import com.cricketauction.common.security.TokenClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Look up a registered user's name by mobile number before saving a team owner or player (FEAT-022).
 */
@RestController
@RequestMapping("/api/v1/users")
class UserLookupController {

    private final UserDirectoryService users;
    private final GuestService guests;

    UserLookupController(UserDirectoryService users, GuestService guests) {
        this.users = users;
        this.guests = guests;
    }

    @GetMapping("/lookup")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Look up a registered user's name by 10-digit Indian mobile number")
    @ApiResponse(responseCode = "200", description = "Registered user found")
    @ApiResponse(responseCode = "400", description = "Invalid phone format (VALIDATION_FAILED)")
    @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token (UNAUTHENTICATED)")
    @ApiResponse(responseCode = "403", description = "Missing AUCTIONEER role (FORBIDDEN)")
    @ApiResponse(responseCode = "404", description = "No registered user has this mobile number (PHONE_NOT_REGISTERED)")
    @ApiResponse(responseCode = "429", description = "A guest made too many lookups today (LOOKUP_RATE_LIMITED)")
    UserLookupResponse lookup(@RequestParam(name = "phone", required = false) String phone,
                              @AuthenticationPrincipal Jwt jwt) {
        String phoneE164 = InputValidator.lookupPhoneE164(phone);
        if (TokenClaims.isGuest(jwt)) {
            // FEAT-029 BR-4: a guest's lookups are counted, found or not
            guests.countGuestLookup(Long.parseLong(jwt.getSubject()));
        }
        return users.lookupByPhone(phoneE164);
    }
}
