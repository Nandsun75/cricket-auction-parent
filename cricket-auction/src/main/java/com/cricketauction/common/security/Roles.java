package com.cricketauction.common.security;

/**
 * Application roles. Only {@link #AUCTIONEER} is used today; the others are reserved so endpoints can be
 * opened to them later without changing the security model. Use with {@code @PreAuthorize("hasRole('AUCTIONEER')")}.
 */
public enum Roles {
    AUCTIONEER,
    ADMIN,
    TEAM_OWNER,
    VIEWER
}
