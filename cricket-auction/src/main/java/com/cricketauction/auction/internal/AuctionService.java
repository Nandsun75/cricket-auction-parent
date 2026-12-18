package com.cricketauction.auction.internal;

import com.cricketauction.auction.AuctionCompleted;
import com.cricketauction.auction.AuctionCompleting;
import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionParticipation;
import com.cricketauction.auction.AuctionStarted;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.BidSlab;
import com.cricketauction.auction.ParticipationProvider;
import com.cricketauction.auction.ParticipationRole;
import com.cricketauction.auction.PlayerCountProvider;
import com.cricketauction.auction.TeamCountProvider;
import com.cricketauction.auction.TeamCountProvider.OwnerStatusCounts;
import com.cricketauction.auction.TeamParticipation;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Auction CRUD and participation list (FEAT-002), start readiness and action items (FEAT-017), Start (FEAT-008).
 */
@Service
class AuctionService {

    private static final int PUBLIC_ID_ATTEMPTS = 5;

    private final AuctionRepository repository;
    private final PlayerCountProvider playerCounts;
    private final TeamCountProvider teamCounts;
    private final List<ParticipationProvider> participationProviders;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final AuctionMetrics metrics;

    AuctionService(
            AuctionRepository repository,
            PlayerCountProvider playerCounts,
            TeamCountProvider teamCounts,
            List<ParticipationProvider> participationProviders,
            ApplicationEventPublisher events,
            Clock clock,
            AuctionMetrics metrics) {
        this.repository = repository;
        this.playerCounts = playerCounts;
        this.teamCounts = teamCounts;
        this.participationProviders = List.copyOf(participationProviders);
        this.events = events;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Transactional
    AuctionResponse create(long ownerUserId, AuctionValidator.ValidAuction valid) {
        return insertAuction(ownerUserId, valid);
    }

    /**
     * Create for a guest (FEAT-029 BR-3, ADR-0026): a guest owns at most one auction that is not COMPLETED, else
     * 409 GUEST_AUCTION_LIMIT. The check runs under a per-owner lock so concurrent creates cannot both pass.
     */
    @Transactional
    AuctionResponse createAsGuest(long ownerUserId, AuctionValidator.ValidAuction valid) {
        repository.lockOwnerForCreate(ownerUserId);
        if (repository.countNotCompletedByOwner(ownerUserId) > 0) {
            FinalLog.event("domain", "auction.guest-limit");
            throw new ApiException(HttpStatus.CONFLICT, "GUEST_AUCTION_LIMIT",
                    "A guest can have one auction at a time. Complete it, or register to create more.");
        }
        return insertAuction(ownerUserId, valid);
    }

    private AuctionResponse insertAuction(long ownerUserId, AuctionValidator.ValidAuction valid) {
        Instant now = nowMicros();
        AuctionValidator.validateStartTimeRange(valid.scheduledStartAt(), now);

        long id = insertWithUniquePublicId(ownerUserId, valid, now);
        repository.insertSlabs(id, valid.bidSlabs());

        AuctionRow saved = repository.findById(id).orElseThrow();
        FinalLog.event("domain", "auction.created", "publicId=" + saved.publicId());
        metrics.created();
        return AuctionResponse.from(saved, valid.bidSlabs(), true, now);
    }

    @Transactional(readOnly = true)
    AuctionResponse get(String publicId, Long actingUserId) {
        AuctionRow row = repository.findByPublicId(publicId)
                .orElseThrow(AuctionService::notFound);
        List<BidSlab> slabs = repository.findSlabs(row.id());
        boolean canManage = actingUserId != null && row.ownerUserId() == actingUserId;
        AuctionResponse response = AuctionResponse.from(row, slabs, canManage, nowMicros());
        if (row.status() != AuctionStatus.DRAFT) {
            return response;
        }
        // FEAT-017 BR-10, BR-11: DRAFT only, GET only; counted without a lock (Start re-checks, FEAT-008).
        OwnerStatusCounts owners = Objects.requireNonNullElse(
                teamCounts.ownerStatusCounts(row.id()), OwnerStatusCounts.ZERO);
        int players = playerCounts.countAvailablePlayers(row.id());
        int retained = playerCounts.countRetainedPlayers(row.id());
        StartReadiness readiness = StartEligibility.readiness(
                players, retained, row.minPlayersPerTeam(), row.maxPlayersPerTeam(), owners);
        List<ActionItem> items = canManage
                ? StartEligibility.actionItems(readiness, row.minPlayersPerTeam(), row.maxPlayersPerTeam())
                : null;
        return response.withStart(readiness, items);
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

        Map<Long, List<ActionItem>> actionItemsByAuction = actionItemsForOwnedDrafts(rows, userId);
        List<AuctionListItem> items = rows.stream()
                .map(row -> toListItem(row, userId, rolesByAuction, teamByAuction, actionItemsByAuction))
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

        checkRetentionsStillFit(existing.id(), valid);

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
        metrics.deleted();
    }

    /**
     * Starts a DRAFT auction (FEAT-008). Check order (BR-10, ADR-0018): 404 AUCTION_NOT_FOUND → 403
     * NOT_AUCTION_OWNER → 409 AUCTION_NOT_STARTABLE → 409 OWNER_HAS_LIVE_AUCTION → 409 BULK_UPLOAD_IN_PROGRESS →
     * 409 START_PRECONDITIONS_NOT_MET. The auction row is locked {@code FOR UPDATE}, so team and player writers
     * ({@code FOR SHARE} / {@code FOR UPDATE}) land either before Start and are counted, or after it (BR-9).
     */
    @Transactional
    AuctionResponse start(String publicId, long actingUserId) {
        AuctionRow row = repository.lockForStart(publicId).orElseThrow(AuctionService::notFound);
        if (row.ownerUserId() != actingUserId) {
            throw notOwner();
        }
        if (row.status() != AuctionStatus.DRAFT) {
            FinalLog.event("lifecycle", "start.rejected", "status=" + row.status());
            throw new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_STARTABLE",
                    "Auction can only be started from DRAFT; it is " + row.status() + ".");
        }
        repository.findLivePublicIdByOwner(row.ownerUserId()).ifPresent(live -> {
            throw ownerHasLiveAuction(live);
        });
        if (playerCounts.isBulkUploadRunning(row.id())) {
            throw new ApiException(HttpStatus.CONFLICT, "BULK_UPLOAD_IN_PROGRESS",
                    "Auction cannot be started while a player bulk upload is running.");
        }

        OwnerStatusCounts owners = Objects.requireNonNullElse(
                teamCounts.ownerStatusCounts(row.id()), OwnerStatusCounts.ZERO);
        int players = playerCounts.countAvailablePlayers(row.id());
        int retained = playerCounts.countRetainedPlayers(row.id());
        StartReadiness readiness = StartEligibility.readiness(
                players, retained, row.minPlayersPerTeam(), row.maxPlayersPerTeam(), owners);
        List<StartViolation> violations = StartEligibility.violations(
                readiness, row.minPlayersPerTeam(), row.maxPlayersPerTeam());
        if (!violations.isEmpty()) {
            FinalLog.event("lifecycle", "start.rejected", "teams=" + readiness.teams() + " players="
                    + readiness.players() + " required=" + readiness.minPlayersToStart());
            throw new ApiException(HttpStatus.CONFLICT, "START_PRECONDITIONS_NOT_MET",
                    violations.getFirst().detail())
                    .withProperty("violations", violations);
        }

        Instant startedAt = nowMicros();
        if (!repository.markLive(row.id(), startedAt)) {
            // ADR-0018 step 4: a concurrent Start of another auction of this owner committed first.
            throw ownerHasLiveAuction(repository.findLivePublicIdByOwner(row.ownerUserId()).orElse(null));
        }
        boolean startedEarly = startedAt.isBefore(row.scheduledStartAt());
        FinalLog.event("lifecycle", "auction.started", "startedEarly=" + startedEarly);
        metrics.started(startedEarly);
        publishAfterCommit(new AuctionStarted(row.id(), row.scheduledStartAt(), startedAt, startedEarly));

        AuctionRow saved = repository.findById(row.id()).orElseThrow();
        return AuctionResponse.from(saved, repository.findSlabs(row.id()), true, startedAt)
                .withStartedEarly(startedEarly);
    }

    /**
     * Completes a LIVE auction (FEAT-010). Check order (BR-11): 404 AUCTION_NOT_FOUND → 403 NOT_AUCTION_OWNER →
     * 409 AUCTION_NOT_COMPLETABLE → 409 BIDDING_IN_PROGRESS. Holds {@code FOR UPDATE} on the auction row (BR-10)
     * so no player write can land between the {@code AVAILABLE} count and the synchronous {@link AuctionCompleting}
     * transition.
     */
    @Transactional
    AuctionResponse complete(String publicId, long actingUserId) {
        AuctionRow row = repository.lockForComplete(publicId).orElseThrow(AuctionService::notFound);
        if (row.ownerUserId() != actingUserId) {
            throw notOwner();
        }
        if (row.status() != AuctionStatus.LIVE) {
            FinalLog.event("lifecycle", "complete.rejected", "status=" + row.status());
            throw new ApiException(HttpStatus.CONFLICT, "AUCTION_NOT_COMPLETABLE",
                    "Only a LIVE auction can be completed.");
        }
        if (playerCounts.hasPlayerInBidding(row.id())) {
            FinalLog.event("lifecycle", "complete.rejected", "reason=BIDDING_IN_PROGRESS");
            throw new ApiException(HttpStatus.CONFLICT, "BIDDING_IN_PROGRESS",
                    "Cannot complete auction while a player is in bidding.");
        }

        int unsoldCount = playerCounts.countPlayersWithStatusAvailable(row.id());
        Instant completedAt = nowMicros();
        repository.markCompleted(row.id(), completedAt);
        events.publishEvent(new AuctionCompleting(row.id(), completedAt));
        FinalLog.event("lifecycle", "auction.completed", "unsold=" + unsoldCount);
        metrics.completed(row.startedAt() == null ? null : Duration.between(row.startedAt(), completedAt));
        publishAfterCommit(new AuctionCompleted(row.id(), row.startedAt(), completedAt));

        AuctionRow saved = repository.findById(row.id()).orElseThrow();
        return AuctionResponse.from(saved, repository.findSlabs(row.id()), true, completedAt);
    }

    /**
     * FEAT-027 BR-9 (ADR-0027): an edit must not drop the budget below a team's spend, or {@code maxPlayersPerTeam}
     * / {@code maxRetainedPerTeam} below a team's retained count (turning retentions off counts as 0). Runs after
     * the row update, so retentions (auction row locked FOR UPDATE / FOR SHARE) cannot change in between; a
     * violation rolls the edit back with 409 {@code VALIDATION_FAILED}.
     */
    private void checkRetentionsStillFit(long auctionId, AuctionValidator.ValidAuction valid) {
        List<Map<String, String>> errors = new ArrayList<>(3);
        long highestSpend = teamCounts.highestTeamSpend(auctionId);
        if (valid.budgetPerTeam() < highestSpend) {
            errors.add(fieldError("budgetPerTeam",
                    "must be at least " + highestSpend + ", the most a team has already spent on retained players"));
        }
        int highestRetained = playerCounts.highestRetainedCountPerTeam(auctionId);
        if (highestRetained > 0) {
            if (valid.maxPlayersPerTeam() < highestRetained) {
                errors.add(fieldError("maxPlayersPerTeam",
                        "must be at least " + highestRetained + ", the most players a team has retained"));
            }
            Integer maxRetained = valid.maxRetainedPerTeam();
            if (maxRetained == null || maxRetained < highestRetained) {
                errors.add(fieldError("maxRetainedPerTeam",
                        "must be at least " + highestRetained + ", the most players a team has retained;"
                                + " release retained players first"));
            }
        }
        if (!errors.isEmpty()) {
            FinalLog.event("lifecycle", "edit.rejected", "reason=RETAINED_PLAYERS");
            throw new ApiException(HttpStatus.CONFLICT, "VALIDATION_FAILED",
                    "The new settings do not fit the players already retained.")
                    .withProperty("fieldErrors", List.copyOf(errors));
        }
    }

    private static Map<String, String> fieldError(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private void publishAfterCommit(Object event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            events.publishEvent(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                events.publishEvent(event);
            }
        });
    }

    private static ApiException ownerHasLiveAuction(String liveAuctionId) {
        return new ApiException(HttpStatus.CONFLICT, "OWNER_HAS_LIVE_AUCTION",
                "You already have a LIVE auction; complete it before starting another.")
                .withProperty("liveAuctionId", liveAuctionId);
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

    /**
     * Action items of the caller's own DRAFT auctions on one page (FEAT-017 BR-11), with one batch call per
     * provider for the whole page and none when the page has no such item (BR-12, FEAT-002 BR-20).
     */
    private Map<Long, List<ActionItem>> actionItemsForOwnedDrafts(List<AuctionRow> rows, long userId) {
        List<AuctionRow> ownedDrafts = rows.stream()
                .filter(row -> row.ownerUserId() == userId && row.status() == AuctionStatus.DRAFT)
                .toList();
        if (ownedDrafts.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = ownedDrafts.stream().map(AuctionRow::id).toList();
        Map<Long, OwnerStatusCounts> ownersById = Objects.requireNonNullElse(
                teamCounts.ownerStatusCountsByAuction(ids), Map.of());
        Map<Long, Integer> playersById = Objects.requireNonNullElse(
                playerCounts.countAvailablePlayersByAuction(ids), Map.of());
        Map<Long, Integer> retainedById = Objects.requireNonNullElse(
                playerCounts.countRetainedPlayersByAuction(ids), Map.of());
        Map<Long, List<ActionItem>> result = new HashMap<>();
        for (AuctionRow row : ownedDrafts) {
            OwnerStatusCounts owners = ownersById.getOrDefault(row.id(), OwnerStatusCounts.ZERO);
            int players = playersById.getOrDefault(row.id(), 0);
            int retained = retainedById.getOrDefault(row.id(), 0);
            StartReadiness readiness = StartEligibility.readiness(
                    players, retained, row.minPlayersPerTeam(), row.maxPlayersPerTeam(), owners);
            result.put(row.id(), StartEligibility.actionItems(
                    readiness, row.minPlayersPerTeam(), row.maxPlayersPerTeam()));
        }
        return result;
    }

    private static AuctionListItem toListItem(
            AuctionRow row,
            long userId,
            Map<Long, EnumSet<ParticipationRole>> rolesByAuction,
            Map<Long, TeamParticipation> teamByAuction,
            Map<Long, List<ActionItem>> actionItemsByAuction) {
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
                teamByAuction.get(row.id()),
                actionItemsByAuction.get(row.id()),
                row.imageUrl());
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
