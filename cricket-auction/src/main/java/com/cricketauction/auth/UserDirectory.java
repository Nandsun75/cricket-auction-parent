package com.cricketauction.auth;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only public API of the {@code auth} module for looking up registered users by E.164 mobile number
 * or id (ADR-0023, FEAT-022). Used by {@code team} and {@code player}.
 */
public interface UserDirectory {

    Optional<UserSummary> findByPhone(String phoneE164);

    Optional<UserSummary> findById(long id);

    /** Batch lookup returning all matching users keyed by user id in a single query. */
    Map<Long, UserSummary> findByIds(Collection<Long> ids);
}
