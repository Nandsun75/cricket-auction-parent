package com.cricketauction.common.security;

/**
 * SPI implemented by the {@code auth} module: whether a user id still belongs to a guest (ADR-0026). A guest
 * access token ({@code guest = true}) is only accepted while its user is still a guest, so the old guest token
 * stops working once the guest registered or was merged into an existing account (FEAT-030 AC-2, BR-5).
 */
public interface ActiveGuestCheck {

    boolean isActiveGuest(long userId);
}
