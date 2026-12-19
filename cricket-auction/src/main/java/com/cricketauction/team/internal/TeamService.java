package com.cricketauction.team.internal;

import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.common.validation.ImageUpload;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobCleanups;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import com.cricketauction.team.OwnerStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Team CRUD, logo upload/download and auction-deletion cleanup (FEAT-003, FEAT-014), owner accept/reject (FEAT-017). */
@Service
class TeamService {

    private final TeamRepository repository;
    private final AuctionGuard auctionGuard;
    private final AuctionDirectory auctionDirectory;
    private final UserDirectory userDirectory;
    private final BlobStorage blobStorage;
    private final TeamProperties properties;
    private final Clock clock;

    TeamService(
            TeamRepository repository,
            AuctionGuard auctionGuard,
            AuctionDirectory auctionDirectory,
            UserDirectory userDirectory,
            BlobStorage blobStorage,
            TeamProperties properties,
            Clock clock) {
        this.repository = repository;
        this.auctionGuard = auctionGuard;
        this.auctionDirectory = auctionDirectory;
        this.userDirectory = userDirectory;
        this.blobStorage = blobStorage;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    TeamResponse create(String auctionPublicId, long actingUserId, TeamValidator.ValidTeam valid) {
        AuctionRef auction = auctionGuard.lockForAdd(auctionPublicId, actingUserId, ChangeScope.TEAMS);

        int currentTeams = repository.countByAuctionId(auction.id());
        if (currentTeams >= properties.maxTeams()) {
            throw new ApiException(HttpStatus.CONFLICT, "TEAM_LIMIT_REACHED",
                    "This auction has reached the maximum of " + properties.maxTeams() + " teams.")
                    .withProperty("currentTeams", currentTeams)
                    .withProperty("maxTeams", properties.maxTeams());
        }

        UserSummary owner = resolveRegisteredOwner(valid.ownerPhoneE164(), auction.ownerUserId());
        if (repository.existsByAuctionIdAndOwnerUserId(auction.id(), owner.id())) {
            throw ownerAlreadyHasTeam();
        }
        if (repository.existsByAuctionIdAndNameIgnoreCase(auction.id(), valid.name())) {
            throw teamNameTaken();
        }

        Instant now = nowMicros();
        long id;
        try {
            id = repository.insert(auction.id(), valid.name(), owner.id(), now);
        } catch (DuplicateKeyException e) {
            throw mapUniqueViolation(e);
        }

        TeamRow saved = repository.findByIdAndAuctionId(id, auction.id()).orElseThrow();
        FinalLog.event("domain", "team.created", "auctionId=" + auctionPublicId + " teamId=" + saved.id());
        return TeamResponse.from(auction, saved, owner, true);
    }

    @Transactional(readOnly = true)
    List<TeamResponse> list(String auctionPublicId, Long actingUserId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        List<TeamRow> rows = repository.findByAuctionIdOrderByIdAsc(auction.id());
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<Long> ownerIds = rows.stream().map(TeamRow::ownerUserId).collect(Collectors.toSet());
        Map<Long, UserSummary> ownersById = userDirectory.findByIds(ownerIds);
        return rows.stream()
                .map(row -> {
                    UserSummary owner = ownersById.get(row.ownerUserId());
                    if (owner == null) {
                        throw new IllegalStateException("Missing owner user " + row.ownerUserId() + " for team " + row.id());
                    }
                    boolean showPhone = canSeeMaskedPhone(actingUserId, auction.ownerUserId(), row.ownerUserId());
                    return TeamResponse.from(auction, row, owner, showPhone);
                })
                .toList();
    }

    @Transactional(readOnly = true)
    TeamResponse get(String auctionPublicId, String rawTeamId, Long actingUserId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        long teamId = parseTeamIdOrThrow(rawTeamId);
        TeamRow row = repository.findByIdAndAuctionId(teamId, auction.id())
                .orElseThrow(TeamService::teamNotFound);
        UserSummary owner = userDirectory.findById(row.ownerUserId())
                .orElseThrow(() -> new IllegalStateException(
                        "Missing owner user " + row.ownerUserId() + " for team " + row.id()));
        boolean showPhone = canSeeMaskedPhone(actingUserId, auction.ownerUserId(), row.ownerUserId());
        return TeamResponse.from(auction, row, owner, showPhone);
    }

    @Transactional
    TeamResponse update(
            String auctionPublicId,
            String rawTeamId,
            long actingUserId,
            TeamValidator.ValidUpdate update) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.TEAMS);
        long teamId = parseTeamIdOrThrow(rawTeamId);
        TeamRow existing = repository.findByIdAndAuctionId(teamId, auction.id())
                .orElseThrow(TeamService::teamNotFound);

        if (existing.version() != update.version()) {
            throw new OptimisticLockingFailureException("team " + teamId + " version " + update.version());
        }

        TeamValidator.ValidTeam valid = update.team();
        UserSummary owner = resolveRegisteredOwner(valid.ownerPhoneE164(), auction.ownerUserId());
        if (owner.id() != existing.ownerUserId()
                && repository.existsByAuctionIdAndOwnerUserIdExcludingTeam(auction.id(), owner.id(), existing.id())) {
            throw ownerAlreadyHasTeam();
        }
        if (repository.existsByAuctionIdAndNameIgnoreCaseExcludingTeam(auction.id(), valid.name(), existing.id())) {
            throw teamNameTaken();
        }

        boolean ownerChanged = owner.id() != existing.ownerUserId();
        OwnerStatus nextStatus = ownerChanged ? OwnerStatus.PENDING : existing.ownerStatus();
        Instant nextRespondedAt = ownerChanged ? null : existing.ownerRespondedAt();

        Instant now = nowMicros();
        int updatedRows;
        try {
            updatedRows = repository.update(
                    existing.id(),
                    auction.id(),
                    update.version(),
                    valid.name(),
                    owner.id(),
                    nextStatus,
                    nextRespondedAt,
                    now);
        } catch (DuplicateKeyException e) {
            throw mapUniqueViolation(e);
        }
        if (updatedRows == 0) {
            throw new OptimisticLockingFailureException("team " + teamId + " version " + update.version());
        }

        TeamRow saved = repository.findByIdAndAuctionId(existing.id(), auction.id()).orElseThrow();
        FinalLog.event("domain", "team.updated", "auctionId=" + auctionPublicId + " teamId=" + saved.id());
        return TeamResponse.from(auction, saved, owner, true);
    }

    @Transactional
    void delete(String auctionPublicId, String rawTeamId, long actingUserId) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.TEAMS);
        long teamId = parseTeamIdOrThrow(rawTeamId);
        int squadSize = repository.squadSize(teamId, auction.id());
        if (squadSize > 0) {
            // FEAT-027 BR-9: in DRAFT a squad holds only retained players; they must be released first.
            throw new ApiException(HttpStatus.CONFLICT, "TEAM_HAS_RETAINED_PLAYERS",
                    "Team has retained players; release them before removing the team.")
                    .withProperty("retainedPlayers", squadSize);
        }
        TeamRepository.DeleteResult result = repository.deleteByIdAndAuctionId(teamId, auction.id());
        if (!result.deleted()) {
            throw teamNotFound();
        }
        if (result.logoKey() != null) {
            BlobCleanups.deleteAfterCommit(blobStorage, List.of(result.logoKey()));
        }
        FinalLog.event("domain", "team.deleted", "auctionId=" + auctionPublicId + " teamId=" + teamId);
    }

    @Transactional
    TeamResponse uploadLogo(
            String auctionPublicId,
            String rawTeamId,
            long actingUserId,
            ImageUpload.ValidatedImage logo) {
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.TEAMS);
        long teamId = parseTeamIdOrThrow(rawTeamId);
        TeamRow existing = repository.findByIdAndAuctionId(teamId, auction.id())
                .orElseThrow(TeamService::teamNotFound);

        String newKey = "teams/" + auction.id() + "/" + teamId + "/" + UUID.randomUUID() + logo.extension();
        blobStorage.put(newKey, logo.contentType(), logo.bytes());
        BlobCleanups.deleteAfterRollback(blobStorage, newKey);

        int updated = repository.updateLogo(teamId, auction.id(), newKey, logo.contentType(), nowMicros());
        if (updated == 0) {
            BlobCleanups.deleteQuietly(blobStorage, newKey);
            throw teamNotFound();
        }

        if (existing.logoKey() != null) {
            BlobCleanups.deleteAfterCommit(blobStorage, List.of(existing.logoKey()));
        }
        FinalLog.event("blob", "logo.upload");
        TeamRow saved = repository.findByIdAndAuctionId(teamId, auction.id()).orElseThrow();
        UserSummary owner = userDirectory.findById(saved.ownerUserId())
                .orElseThrow(() -> new IllegalStateException(
                        "Missing owner user " + saved.ownerUserId() + " for team " + saved.id()));
        return TeamResponse.from(auction, saved, owner, true);
    }

    @Transactional(readOnly = true)
    StoredBlob getLogo(String auctionPublicId, String rawTeamId) {
        AuctionRef auction = auctionDirectory.find(auctionPublicId);
        long teamId = parseTeamIdOrThrow(rawTeamId);
        TeamRow row = repository.findByIdAndAuctionId(teamId, auction.id())
                .orElseThrow(TeamService::teamNotFound);
        if (row.logoKey() == null) {
            throw logoNotFound();
        }
        return blobStorage.get(row.logoKey()).orElseThrow(TeamService::logoNotFound);
    }

    /**
     * The team's owner accepts or declines the invitation (FEAT-017 BR-1..BR-7). Check order inside one
     * transaction: guard (404 AUCTION_NOT_FOUND, auction row FOR SHARE) → 404 TEAM_NOT_FOUND → 403 NOT_TEAM_OWNER
     * → 409 AUCTION_LOCKED. The same answer again is idempotent (version unchanged).
     */
    @Transactional
    TeamResponse respond(String auctionPublicId, String rawTeamId, long actingUserId, OwnerStatus answer) {
        if (answer == OwnerStatus.PENDING) {
            throw new IllegalArgumentException("An owner answer is ACCEPTED or REJECTED");
        }
        AuctionRef auction = auctionGuard.lockForChange(auctionPublicId, actingUserId, ChangeScope.TEAM_OWNER_RESPONSE);
        long teamId = parseTeamIdOrThrow(rawTeamId);
        TeamRow existing = repository.findByIdAndAuctionId(teamId, auction.id())
                .orElseThrow(TeamService::teamNotFound);
        if (existing.ownerUserId() != actingUserId) {
            throw notTeamOwner();
        }
        if (auction.status() != AuctionStatus.DRAFT) {
            FinalLog.event("lifecycle", "edit.rejected", "scope=" + ChangeScope.TEAM_OWNER_RESPONSE
                    + " status=" + auction.status());
            throw new ApiException(HttpStatus.CONFLICT, "AUCTION_LOCKED",
                    "Auction can no longer be edited in status " + auction.status() + ".");
        }

        int updated = repository.updateOwnerResponse(teamId, auction.id(), actingUserId, answer, nowMicros());
        TeamRow saved = repository.findByIdAndAuctionId(teamId, auction.id())
                .orElseThrow(TeamService::teamNotFound);
        if (updated == 0) {
            // Re-read tells apart an idempotent repeat from a concurrent owner change or delete.
            if (saved.ownerUserId() != actingUserId) {
                throw notTeamOwner();
            }
            if (saved.ownerStatus() != answer) {
                throw new IllegalStateException("Owner response for team " + teamId + " was not applied");
            }
        }
        UserSummary owner = userDirectory.findById(saved.ownerUserId())
                .orElseThrow(() -> new IllegalStateException(
                        "Missing owner user " + saved.ownerUserId() + " for team " + saved.id()));
        FinalLog.event("domain", answer == OwnerStatus.ACCEPTED ? "team.owner.accepted" : "team.owner.rejected",
                "auctionId=" + auctionPublicId + " teamId=" + teamId + " changed=" + (updated > 0));
        return TeamResponse.from(auction, saved, owner, true);
    }

    @EventListener
    void onAuctionDeleting(AuctionDeleting event) {
        List<String> logoKeys = repository.deleteByAuctionId(event.auctionId());
        BlobCleanups.deleteAfterCommit(blobStorage, logoKeys);
    }

    private UserSummary resolveRegisteredOwner(String phoneE164, long auctionOwnerUserId) {
        UserSummary owner = userDirectory.findByPhone(phoneE164)
                .orElseThrow(TeamService::ownerNotRegistered);
        if (owner.id() == auctionOwnerUserId) {
            throw new ApiException(HttpStatus.CONFLICT, "AUCTIONEER_CANNOT_OWN_TEAM",
                    "The auctioneer cannot own a team in their own auction.");
        }
        return owner;
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static long parseTeamIdOrThrow(String rawTeamId) {
        return TeamValidator.parsePositiveTeamId(rawTeamId)
                .orElseThrow(TeamService::teamNotFound);
    }

    private static boolean canSeeMaskedPhone(Long actingUserId, long auctionOwnerId, long teamOwnerId) {
        return actingUserId != null && (actingUserId == auctionOwnerId || actingUserId == teamOwnerId);
    }

    private static RuntimeException mapUniqueViolation(DuplicateKeyException e) {
        String message = e.getMessage();
        if (message != null && message.contains("team_one_team_per_owner")) {
            return ownerAlreadyHasTeam();
        }
        if (message != null && message.contains("team_unique_name_per_auction")) {
            return teamNameTaken();
        }
        return e;
    }

    private static ApiException teamNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "TEAM_NOT_FOUND", "Team not found.");
    }

    private static ApiException logoNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "LOGO_NOT_FOUND", "Team logo not found.");
    }

    private static ApiException notTeamOwner() {
        return new ApiException(HttpStatus.FORBIDDEN, "NOT_TEAM_OWNER",
                "Only the owner of this team can answer the invitation.");
    }

    private static ApiException ownerNotRegistered() {
        return new ApiException(HttpStatus.NOT_FOUND, "OWNER_NOT_REGISTERED",
                "No registered user has this mobile number.");
    }

    private static ApiException ownerAlreadyHasTeam() {
        return new ApiException(HttpStatus.CONFLICT, "OWNER_ALREADY_HAS_TEAM",
                "This user already owns a team in this auction.");
    }

    private static ApiException teamNameTaken() {
        return new ApiException(HttpStatus.CONFLICT, "TEAM_NAME_TAKEN",
                "A team with this name already exists in this auction.");
    }
}
