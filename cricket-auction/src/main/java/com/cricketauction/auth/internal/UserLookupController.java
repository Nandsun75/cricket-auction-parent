package com.cricketauction.auth.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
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

    UserLookupController(UserDirectoryService users) {
        this.users = users;
    }

    @GetMapping("/lookup")
    @PreAuthorize("hasRole('AUCTIONEER')")
    @Operation(summary = "Look up a registered user's name by 10-digit Indian mobile number")
    @ApiResponse(responseCode = "200", description = "Registered user found")
    @ApiResponse(responseCode = "400", description = "Invalid phone format (VALIDATION_FAILED)")
    @ApiResponse(responseCode = "401", description = "Missing or invalid bearer token (UNAUTHENTICATED)")
    @ApiResponse(responseCode = "403", description = "Missing AUCTIONEER role (FORBIDDEN)")
    @ApiResponse(responseCode = "404", description = "No registered user has this mobile number (PHONE_NOT_REGISTERED)")
    UserLookupResponse lookup(@RequestParam(name = "phone", required = false) String phone) {
        return users.lookupByPhone(InputValidator.lookupPhoneE164(phone));
    }
}
