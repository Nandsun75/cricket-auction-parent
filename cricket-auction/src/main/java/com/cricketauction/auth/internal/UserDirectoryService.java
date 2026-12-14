package com.cricketauction.auth.internal;

import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implements {@link UserDirectory} for other modules and serves the HTTP user lookup (FEAT-022).
 */
@Service
class UserDirectoryService implements UserDirectory {

    private final UserRepository users;

    UserDirectoryService(UserRepository users) {
        this.users = users;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserSummary> findByPhone(String phoneE164) {
        if (phoneE164 == null || phoneE164.isBlank()) {
            return Optional.empty();
        }
        return users.findByPhone(phoneE164);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserSummary> findById(long id) {
        return users.findById(id);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, UserSummary> findByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        return users.findByIds(ids).stream()
                .collect(Collectors.toUnmodifiableMap(UserSummary::id, Function.identity()));
    }

    @Transactional(readOnly = true)
    UserLookupResponse lookupByPhone(String phoneE164) {
        Optional<UserSummary> found = users.findByPhone(phoneE164);
        FinalLog.event("auth", "user.lookup", found.isPresent() ? "found=true" : "found=false");
        UserSummary user = found.orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND, "PHONE_NOT_REGISTERED",
                "No registered user has this mobile number."));
        return new UserLookupResponse(user.firstName(), user.lastName());
    }
}
