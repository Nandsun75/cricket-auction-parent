/**
 * Authentication and users: login, JWT issuing, roles (AUCTIONEER now; ADMIN, TEAM_OWNER, VIEWER later).
 * <p>
 * Module rules: other modules may only use this module's public API in this package (services, DTOs,
 * events). Its {@code internal} sub-packages, tables and repositories are private to it.
 */
@org.springframework.modulith.ApplicationModule(allowedDependencies = "common")
package com.cricketauction.auth;
