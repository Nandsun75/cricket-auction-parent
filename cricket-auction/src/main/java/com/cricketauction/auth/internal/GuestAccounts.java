package com.cricketauction.auth.internal;

import com.cricketauction.auth.GuestMerged;
import com.cricketauction.auth.LiveAuctionOwnership;
import com.cricketauction.auth.internal.OtpRequestRepository.CountedTry;
import com.cricketauction.auth.internal.UserRepository.UserRow;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import java.time.Instant;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Keeps a guest's auctions when the guest verifies a register or login OTP (FEAT-030, ADR-0026 decision 4). Runs
 * inside the verify transaction, after the challenge was consumed:
 * <ul>
 *   <li>register with a new number: the guest row becomes the registered user, same id (BR-2);</li>
 *   <li>login, or register with a number that already has an account: the guest is merged into that account. The
 *       guest row and its sessions are deleted and {@link GuestMerged} is published; the {@code auction} module
 *       moves the auctions after commit (BR-3). If both own a LIVE auction the verify fails with 409
 *       {@code GUEST_MERGE_LIVE_CONFLICT} and the transaction rolls back, so nothing changes (BR-4).</li>
 * </ul>
 */
@Component
class GuestAccounts {

    /** The account the verify signs in to and whether it is a new registration (201) or a login (200). */
    record Result(UserRow user, boolean created) {
    }

    private final UserRepository users;
    private final ObjectProvider<LiveAuctionOwnership> liveAuctions;
    private final ApplicationEventPublisher events;

    GuestAccounts(UserRepository users, ObjectProvider<LiveAuctionOwnership> liveAuctions,
                  ApplicationEventPublisher events) {
        this.users = users;
        this.liveAuctions = liveAuctions;
        this.events = events;
    }

    /**
     * Applies the guest to the verify. Empty when the guest no longer exists or is no longer a guest, so the
     * verify goes on exactly as without a guest token (AC-5).
     */
    Optional<Result> apply(long guestUserId, String purpose, CountedTry counted, Instant now) {
        if (!users.lockGuest(guestUserId)) {
            FinalLog.event("auth", "guest.gone");
            return Optional.empty();
        }
        if (OtpService.REGISTER.equals(purpose)) {
            Optional<UserRow> upgraded = users.upgradeGuest(guestUserId, counted.phoneE164(), counted.firstName(),
                    counted.lastName(), now);
            if (upgraded.isPresent()) {
                FinalLog.event("auth", "guest.upgraded");
                return Optional.of(new Result(upgraded.get(), true));
            }
        }
        UserRow account = users.touchLogin(counted.phoneE164(), now).orElseThrow(GuestAccounts::expired);
        if (ownsLive(guestUserId) && ownsLive(account.id())) {
            FinalLog.event("auth", "guest.merge-live-conflict");
            throw new ApiException(HttpStatus.CONFLICT, "GUEST_MERGE_LIVE_CONFLICT",
                    "You and this account both have a live auction. Complete one of them, then log in again.");
        }
        users.deleteGuest(guestUserId);
        events.publishEvent(new GuestMerged(guestUserId, account.id()));
        FinalLog.event("auth", "guest.merged");
        return Optional.of(new Result(account, false));
    }

    private boolean ownsLive(long userId) {
        LiveAuctionOwnership ownership = liveAuctions.getIfAvailable();
        return ownership != null && ownership.ownsLiveAuction(userId);
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "OTP_EXPIRED",
                "The code has expired. Please request a new one.");
    }
}
