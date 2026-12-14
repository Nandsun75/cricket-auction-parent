package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.auction.ParticipationProvider;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamParticipation;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Auction CRUD and participation list (FEAT-002). */
@Service
class AuctionService {

    private static final int PUBLIC_ID_ATTEMPTS = 5;

    private final AuctionRepository repository;
    private final PlayerCountProvider playerCounts;
    private final List<ParticipationProvider> participationProviders;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    AuctionService(
            AuctionRepository repository,
            PlayerCountProvider playerCounts,
            List<ParticipationProvider> participationProviders,
            ApplicationEventPublisher events,
            Clock clock) {
        this.repository = repository;
        this.playerCounts = playerCounts;
        this.participationProviders = List.copyOf(participationProviders);
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    AuctionResponse create(long ownerUserId, AuctionValidator.ValidAuction valid) {
        Instant now = nowMicros();
        AuctionValidator.validateStartTimeRange(valid.scheduledStartAt(), now);

        long id = insertWithUniquePublicId(ownerUserId, valid, now);
        repository.insertSlabs(id, valid.bidSlabs());

        AuctionRow saved = repository.findById(id).orElseThrow();
        FinalLog.event("domain", "auction.created", "publicId=" + saved.publicId());
        return AuctionResponse.from(saved, valid.bidSlabs(), true, now);
    }

    @Transactional(readOnly = true)
    AuctionResponse get(String publicId, Long actingUserId) {
        AuctionRow row = repository.findByPublicId(publicId)
                .orElseThrow(AuctionService::notFound);
        List<BidSlab> slabs = repository.findSlabs(row.id());
        boolean canManage = actingUserId != null && row.ownerUserId() == actingUserId;
        return AuctionResponse.from(row, slabs, canManage, nowMicros());
    }

    @Transactional(readOnly = true)
    AuctionPageResponse list(long userId, AuctionValidator.ListQuery query) {
        Map<Long, EnumSet<ParticipationRole>> rolesByAuction = new HashMap<>();
        Map<Long, TeamParticipation> teamByAuction = new HashMap<>();

        for (ParticipationProvider provider : participationProviders) {
            List<AuctionParticipation> entries = provider.participations(userId);
            if (entries == null) {
                continue;
            }
            for (AuctionParticipation entry : entries) {
                rolesByAuction.computeIfAbsent(entry.auctionId(), k -> EnumSet.noneOf(ParticipationRole.class))
                        .add(entry.role());
                if (entry.team() != null) {
                    teamByAuction.put(entry.auctionId(), entry.team());
                }
            }
        }

        Set<ParticipationRole> roleFilter = query.roles();
        boolean includeOwned = roleFilter.isEmpty() || roleFilter.contains(ParticipationRole.AUCTIONEER);
        Set<Long> matchingParticipantIds = new HashSet<>();
        for (Map.Entry<Long, EnumSet<ParticipationRole>> entry : rolesByAuction.entrySet()) {
            if (roleFilter.isEmpty() || intersects(entry.getValue(), roleFilter)) {
                matchingParticipantIds.add(entry.getKey());
            }
        }

        long total = repository.countMatching(userId, includeOwned, matchingParticipantIds, query.statuses());
        if (total == 0L) {
            return new AuctionPageResponse(List.of(), query.page(), query.size(), 0L);
        }

        long offset = (long) query.page() * query.size();
        List<AuctionRow> rows = offset >= total
                ? List.of()
                : repository.findPage(userId, includeOwned, matchingParticipantIds, query.statuses(),
                        query.size(), offset);

        List<AuctionListItem> items = rows.stream()
                .map(row -> toListItem(row, userId, rolesByAuction, teamByAuction))
                .toList();
        return new AuctionPageResponse(items, query.page(), query.size(), total);
    }

    @Transactional
    AuctionResponse update(String publicId, long actingUserId, AuctionValidator.ValidUpdate update) {
        AuctionValidator.ValidAuction valid = update.auction();
        Instant now = nowMicros();

        AuctionRow existing = repository.findByPublicId(publicId)
                .orElseThrow(AuctionService::notFound);
        if (existing.ownerUserId() != actingUserId) {
            throw notOwner();
        }
        if (existing.status() != AuctionStatus.DRAFT) {
            FinalLog.event("lifecycle", "edit.rejected", "scope=AUCTION_SETTINGS status=" + existing.status());
            throw auctionLocked(existing.status());
        }
        if (!valid.scheduledStartAt().equals(existing.scheduledStartAt())) {
            AuctionValidator.validateStartTimeRange(valid.scheduledStartAt(), now);
        }

        int updated = repository.updateDraft(existing.id(), update.version(), valid, now);
        if (updated == 0) {
            AuctionRow current = repository.findById(existing.id()).orElseThrow(AuctionService::notFound);
            if (current.status() != AuctionStatus.DRAFT) {
                FinalLog.event("lifecycle", "edit.rejected", "scope=AUCTION_SETTINGS status=" + current.status());
                throw auctionLocked(current.status());
            }
            throw new OptimisticLockingFailureException("auction " + publicId + " version " + update.version());
        }

        boolean priceBoundsChanged = valid.minBid() != existing.minBid()
                || valid.budgetPerTeam() != existing.budgetPerTeam();
        if (priceBoundsChanged) {
            PlayerCountProvider.BasePriceViolations violations = playerCounts.basePriceViolations(
                    existing.id(), valid.minBid(), valid.budgetPerTeam());
            if (violations != null && violations.hasViolations()) {
                int below = violations.belowMinBid();
                int above = violations.aboveBudget();
                String subject = below == 1 ? "1 player has" : below + " players have";
                String detail = subject + " a base price below the new min bid and "
                        + above + " above the new team budget.";
                throw new ApiException(HttpStatus.CONFLICT, "PLAYER_PRICES_OUT_OF_RANGE", detail)
                        .withProperty("playersBelowMinBid", below)
                        .withProperty("playersAboveBudget", above);
            }
        }

        repository.replaceSlabs(existing.id(), valid.bidSlabs());
        AuctionRow saved = repository.findById(existing.id()).orElseThrow();
        FinalLog.event("domain", "auction.updated", "publicId=" + saved.publicId() + " version=" + saved.version());
        return AuctionResponse.from(saved, valid.bidSlabs(), true, now);
    }

    @Transactional
    void delete(String publicId, long actingUserId) {
        AuctionRow row = repository.findByPublicIdForUpdate(publicId)
                .orElseThrow(AuctionService::notFound);
        if (row.ownerUserId() != actingUserId) {
            throw notOwner();
        }
        if (row.status() != AuctionStatus.DRAFT) {
            FinalLog.event("lifecycle", "edit.rejected", "scope=AUCTION_SETTINGS status=" + row.status());
            throw auctionLocked(row.status());
        }
        if (playerCounts.isBulkUploadRunning(row.id())) {
            throw new ApiException(HttpStatus.CONFLICT, "BULK_UPLOAD_IN_PROGRESS",
                    "Auction cannot be deleted while a player bulk upload is running.");
        }
        events.publishEvent(new AuctionDeleting(row.id()));
        repository.deleteById(row.id());
        FinalLog.event("domain", "auction.deleted", "publicId=" + row.publicId());
    }

    private long insertWithUniquePublicId(long ownerUserId, AuctionValidator.ValidAuction valid, Instant now) {
        DuplicateKeyException last = null;
        for (int attempt = 0; attempt < PUBLIC_ID_ATTEMPTS; attempt++) {
            try {
                return repository.insert(ownerUserId, PublicIdGenerator.next(), valid, now);
            } catch (DuplicateKeyException e) {
                last = e;
            }
        }
        throw last;
    }

    private static AuctionListItem toListItem(
            AuctionRow row,
            long userId,
            Map<Long, EnumSet<ParticipationRole>> rolesByAuction,
            Map<Long, TeamParticipation> teamByAuction) {
        boolean isOwner = row.ownerUserId() == userId;
        EnumSet<ParticipationRole> roles = EnumSet.noneOf(ParticipationRole.class);
        if (isOwner) {
            roles.add(ParticipationRole.AUCTIONEER);
        }
        EnumSet<ParticipationRole> external = rolesByAuction.get(row.id());
        if (external != null) {
            roles.addAll(external);
        }
        return new AuctionListItem(
                row.publicId(),
                row.name(),
                row.status(),
                row.scheduledStartAt(),
                row.startedAt(),
                row.completedAt(),
                isOwner,
                List.copyOf(roles),
                teamByAuction.get(row.id()));
    }

    private static boolean intersects(Set<ParticipationRole> left, Set<ParticipationRole> right) {
        for (ParticipationRole role : right) {
            if (left.contains(role)) {
                return true;
            }
        }
        return false;
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction not found.");
    }

    private static ApiException notOwner() {
        return new ApiException(HttpStatus.FORBIDDEN, "NOT_AUCTION_OWNER",
                "Only the auction owner can perform this action.");
    }

    private static ApiException auctionLocked(AuctionStatus status) {
        return new ApiException(HttpStatus.CONFLICT, "AUCTION_LOCKED",
                "Auction can no longer be edited in status " + status + ".");
    }
}
