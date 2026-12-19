package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDeleting;
import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserSummary;
import com.cricketauction.common.validation.ImageUpload;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import com.cricketauction.team.OwnerStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class TeamServiceTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final long AUCTION_ID = 10L;
    private static final long AUCTIONEER_ID = 100L;
    private static final long OWNER1_ID = 201L;
    private static final long OWNER2_ID = 202L;
    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Mock
    TeamRepository repository;
    @Mock
    AuctionGuard auctionGuard;
    @Mock
    AuctionDirectory auctionDirectory;
    @Mock
    UserDirectory userDirectory;
    @Mock
    BlobStorage blobStorage;

    TeamService service;

    @BeforeEach
    void setUp() {
        service = new TeamService(
                repository,
                auctionGuard,
                auctionDirectory,
                userDirectory,
                blobStorage,
                new TeamProperties(100),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void defaultTeamCapIs100() {
        ConfigurationPropertySource empty = new MapConfigurationPropertySource(Map.of());
        TeamProperties bound = new Binder(empty).bindOrCreate("app.auction", TeamProperties.class);
        assertThat(bound.maxTeams()).isEqualTo(100);
    }

    @Test
    void createUsesFirstAndLastNameOrFirstAloneWhenLastNameAbsent() {
        when(auctionGuard.lockForAdd(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.countByAuctionId(AUCTION_ID)).thenReturn(0);
        when(userDirectory.findByPhone("+919876543211"))
                .thenReturn(Optional.of(new UserSummary(OWNER2_ID, "Suresh", null, "98******11")));
        when(repository.existsByAuctionIdAndOwnerUserId(AUCTION_ID, OWNER2_ID)).thenReturn(false);
        when(repository.existsByAuctionIdAndNameIgnoreCase(AUCTION_ID, "Chennai Super")).thenReturn(false);
        when(repository.insert(AUCTION_ID, "Chennai Super", OWNER2_ID, NOW)).thenReturn(7L);
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID)).thenReturn(Optional.of(
                new TeamRow(7L, AUCTION_ID, "Chennai Super", OWNER2_ID, OwnerStatus.PENDING, null,
                        null, null, 0L, 0, 0L, NOW, NOW)));

        TeamResponse created = service.create(
                PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Chennai Super", "9876543211"));

        assertThat(created.id()).isEqualTo(7L);
        assertThat(created.owner().name()).isEqualTo("Suresh");
        assertThat(created.owner().status()).isEqualTo(OwnerStatus.PENDING);
        assertThat(created.owner().phoneMasked()).isEqualTo("98******11");
        assertThat(created.logoUrl()).isNull();
        assertThat(created.purse()).isNull();
    }

    @Test
    void createChecksTeamCapBeforeOwnerLookup() {
        TeamService capped = new TeamService(
                repository, auctionGuard, auctionDirectory, userDirectory, blobStorage,
                new TeamProperties(3), Clock.fixed(NOW, ZoneOffset.UTC));
        when(auctionGuard.lockForAdd(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.countByAuctionId(AUCTION_ID)).thenReturn(3);

        assertThatThrownBy(() -> capped.create(
                PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Fourth", "9876543210")))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status().value()).isEqualTo(409);
                    assertThat(api.errorCode()).isEqualTo("TEAM_LIMIT_REACHED");
                    assertThat(api.properties()).containsEntry("currentTeams", 3).containsEntry("maxTeams", 3);
                });
        verifyNoInteractions(userDirectory);
    }

    @Test
    void createChecksOwnerNotRegisteredThenAuctioneerThenAlreadyHasTeamThenNameTaken() {
        when(auctionGuard.lockForAdd(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.countByAuctionId(AUCTION_ID)).thenReturn(1);

        // 1. Unregistered owner -> 404 OWNER_NOT_REGISTERED (even if name would be taken)
        when(userDirectory.findByPhone("+919999999999")).thenReturn(Optional.empty());
        assertApiError(
                () -> service.create(PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Taken", "9999999999")),
                404, "OWNER_NOT_REGISTERED");

        // 2. Owner is auctioneer -> 409 AUCTIONEER_CANNOT_OWN_TEAM
        when(userDirectory.findByPhone("+919876543200"))
                .thenReturn(Optional.of(new UserSummary(AUCTIONEER_ID, "Boss", "Man", "98******00")));
        assertApiError(
                () -> service.create(PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Taken", "9876543200")),
                409, "AUCTIONEER_CANNOT_OWN_TEAM");

        // 3. Owner already has a team -> 409 OWNER_ALREADY_HAS_TEAM
        when(userDirectory.findByPhone("+919876543210"))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));
        when(repository.existsByAuctionIdAndOwnerUserId(AUCTION_ID, OWNER1_ID)).thenReturn(true);
        assertApiError(
                () -> service.create(PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Taken", "9876543210")),
                409, "OWNER_ALREADY_HAS_TEAM");

        // 4. Name taken -> 409 TEAM_NAME_TAKEN
        when(repository.existsByAuctionIdAndOwnerUserId(AUCTION_ID, OWNER1_ID)).thenReturn(false);
        when(repository.existsByAuctionIdAndNameIgnoreCase(AUCTION_ID, "Taken")).thenReturn(true);
        assertApiError(
                () -> service.create(PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Taken", "9876543210")),
                409, "TEAM_NAME_TAKEN");
    }

    @Test
    void createMapsUniqueIndexViolationsByIndexName() {
        when(auctionGuard.lockForAdd(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.countByAuctionId(AUCTION_ID)).thenReturn(0);
        when(userDirectory.findByPhone("+919876543210"))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));
        when(repository.existsByAuctionIdAndOwnerUserId(AUCTION_ID, OWNER1_ID)).thenReturn(false);
        when(repository.existsByAuctionIdAndNameIgnoreCase(AUCTION_ID, "Hawks")).thenReturn(false);

        when(repository.insert(anyLong(), anyString(), anyLong(), any()))
                .thenThrow(new DuplicateKeyException(
                        "duplicate key value violates unique constraint \"team_one_team_per_owner\""))
                .thenThrow(new DuplicateKeyException(
                        "duplicate key value violates unique constraint \"team_unique_name_per_auction\""));
        assertApiError(
                () -> service.create(PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Hawks", "9876543210")),
                409, "OWNER_ALREADY_HAS_TEAM");

        assertApiError(
                () -> service.create(PUBLIC_ID, AUCTIONEER_ID, new TeamValidator.ValidTeam("Hawks", "9876543210")),
                409, "TEAM_NAME_TAKEN");
    }

    @Test
    void updateChecksStaleVersionBeforeOwnerLookup() {
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID)).thenReturn(Optional.of(
                new TeamRow(7L, AUCTION_ID, "Hawks", OWNER1_ID, OwnerStatus.PENDING, null, null, null, 0L, 0, 2L, NOW, NOW)));

        assertThatThrownBy(() -> service.update(
                PUBLIC_ID, "7", AUCTIONEER_ID,
                new TeamValidator.ValidUpdate(new TeamValidator.ValidTeam("Hawks", "9999999999"), 1L)))
                .isInstanceOf(OptimisticLockingFailureException.class);
        verifyNoInteractions(userDirectory);
    }

    @Test
    void updateKeepsAcceptedStatusWhenOwnerUnchangedAndResetsToPendingWhenOwnerChanged() {
        Instant respondedAt = NOW.minusSeconds(60);
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID)).thenReturn(
                Optional.of(new TeamRow(7L, AUCTION_ID, "Hawks", OWNER1_ID, OwnerStatus.ACCEPTED, respondedAt, null, null, 0L, 0, 0L, NOW, NOW)),
                Optional.of(new TeamRow(7L, AUCTION_ID, "Hyd Hawks", OWNER1_ID, OwnerStatus.ACCEPTED, respondedAt, null, null, 0L, 0, 1L, NOW, NOW)),
                Optional.of(new TeamRow(7L, AUCTION_ID, "Hyd Hawks", OWNER1_ID, OwnerStatus.ACCEPTED, respondedAt, null, null, 0L, 0, 1L, NOW, NOW)),
                Optional.of(new TeamRow(7L, AUCTION_ID, "Hyd Hawks", OWNER2_ID, OwnerStatus.PENDING, null, null, null, 0L, 0, 2L, NOW, NOW)));

        when(userDirectory.findByPhone("+919876543210"))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));
        when(repository.existsByAuctionIdAndNameIgnoreCaseExcludingTeam(AUCTION_ID, "Hyd Hawks", 7L)).thenReturn(false);
        when(repository.update(7L, AUCTION_ID, 0L, "Hyd Hawks", OWNER1_ID, OwnerStatus.ACCEPTED, respondedAt, NOW))
                .thenReturn(1);

        TeamResponse renamed = service.update(
                PUBLIC_ID, "7", AUCTIONEER_ID,
                new TeamValidator.ValidUpdate(new TeamValidator.ValidTeam("Hyd Hawks", "9876543210"), 0L));
        assertThat(renamed.owner().status()).isEqualTo(OwnerStatus.ACCEPTED);

        when(userDirectory.findByPhone("+919876543211"))
                .thenReturn(Optional.of(new UserSummary(OWNER2_ID, "Suresh", null, "98******11")));
        when(repository.existsByAuctionIdAndOwnerUserIdExcludingTeam(AUCTION_ID, OWNER2_ID, 7L)).thenReturn(false);
        when(repository.update(7L, AUCTION_ID, 1L, "Hyd Hawks", OWNER2_ID, OwnerStatus.PENDING, null, NOW))
                .thenReturn(1);

        TeamResponse reassigned = service.update(
                PUBLIC_ID, "7", AUCTIONEER_ID,
                new TeamValidator.ValidUpdate(new TeamValidator.ValidTeam("Hyd Hawks", "9876543211"), 1L));
        assertThat(reassigned.owner().status()).isEqualTo(OwnerStatus.PENDING);
        assertThat(reassigned.owner().name()).isEqualTo("Suresh");
    }

    @Test
    void listRevealsPhoneMaskedOnlyToAuctioneerAndThatTeamsOwner() {
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draftAuction());
        TeamRow t1 = new TeamRow(1L, AUCTION_ID, "Hawks", OWNER1_ID, OwnerStatus.PENDING, null, null, null, 0L, 0, 0L, NOW, NOW);
        TeamRow t2 = new TeamRow(2L, AUCTION_ID, "Kings", OWNER2_ID, OwnerStatus.ACCEPTED, NOW, null, null, 0L, 0, 0L, NOW, NOW);
        when(repository.findByAuctionIdOrderByIdAsc(AUCTION_ID)).thenReturn(List.of(t1, t2));
        when(userDirectory.findByIds(Set.of(OWNER1_ID, OWNER2_ID))).thenReturn(Map.of(
                OWNER1_ID, new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10"),
                OWNER2_ID, new UserSummary(OWNER2_ID, "Suresh", null, "98******11")));

        List<TeamResponse> forAuctioneer = service.list(PUBLIC_ID, AUCTIONEER_ID);
        assertThat(forAuctioneer).extracting(r -> r.owner().phoneMasked())
                .containsExactly("98******10", "98******11");

        List<TeamResponse> forOwner1 = service.list(PUBLIC_ID, OWNER1_ID);
        assertThat(forOwner1).extracting(r -> r.owner().phoneMasked())
                .containsExactly("98******10", null);

        List<TeamResponse> forAnonymous = service.list(PUBLIC_ID, null);
        assertThat(forAnonymous).extracting(r -> r.owner().phoneMasked())
                .containsExactly(null, null);
    }

    @Test
    void deleteThrowsNotFoundWhenNoRowDeleted() {
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.deleteByIdAndAuctionId(99L, AUCTION_ID))
                .thenReturn(new TeamRepository.DeleteResult(false, null));

        assertApiError(() -> service.delete(PUBLIC_ID, "99", AUCTIONEER_ID), 404, "TEAM_NOT_FOUND");
        verifyNoInteractions(blobStorage);
    }

    @Test
    void deleteRefusesTeamThatStillHoldsRetainedPlayers() {
        // FEAT-027 BR-9: release the retained players first.
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.squadSize(7L, AUCTION_ID)).thenReturn(2);

        assertThatThrownBy(() -> service.delete(PUBLIC_ID, "7", AUCTIONEER_ID))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(409);
                    assertThat(e.errorCode()).isEqualTo("TEAM_HAS_RETAINED_PLAYERS");
                    assertThat(e.properties()).containsEntry("retainedPlayers", 2);
                });
        verify(repository, never()).deleteByIdAndAuctionId(anyLong(), anyLong());
        verifyNoInteractions(blobStorage);
    }

    @Test
    void deleteTeamAndAuctionDeletingRemoveLogoBlobs() {
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.deleteByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(new TeamRepository.DeleteResult(true, "teams/10/7/old.jpg"));

        service.delete(PUBLIC_ID, "7", AUCTIONEER_ID);
        verify(blobStorage).delete("teams/10/7/old.jpg");

        when(repository.deleteByAuctionId(AUCTION_ID))
                .thenReturn(List.of("teams/10/1/a.png", "teams/10/2/b.jpg"));
        service.onAuctionDeleting(new AuctionDeleting(AUCTION_ID));
        verify(blobStorage).delete("teams/10/1/a.png");
        verify(blobStorage).delete("teams/10/2/b.jpg");
    }

    @Test
    void uploadLogoFailingBlobPutLeavesDatabaseUnchanged() {
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(teamWithLogo("teams/10/7/old.jpg", "image/jpeg", 2L)));
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BLOB_STORAGE_UNAVAILABLE", "down"))
                .when(blobStorage).put(anyString(), anyString(), any());

        assertApiError(
                () -> service.uploadLogo(PUBLIC_ID, "7", AUCTIONEER_ID,
                        new ImageUpload.ValidatedImage("image/png", ".png", new byte[]{1, 2, 3})),
                503, "BLOB_STORAGE_UNAVAILABLE");

        verify(repository, never()).updateLogo(anyLong(), anyLong(), anyString(), anyString(), any());
        verify(blobStorage, never()).delete(anyString());
    }

    @Test
    void uploadLogoReplacesOldBlobAndKeepsVersionAndOwnerStatus() {
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(teamWithLogo("teams/10/7/old.jpg", "image/jpeg", 2L)))
                .thenReturn(Optional.of(teamWithLogo("teams/10/7/new.png", "image/png", 2L)));
        when(repository.updateLogo(eq(7L), eq(AUCTION_ID), anyString(), eq("image/png"), eq(NOW))).thenReturn(1);
        when(userDirectory.findById(OWNER1_ID))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));

        TeamResponse updated = service.uploadLogo(PUBLIC_ID, "7", AUCTIONEER_ID,
                new ImageUpload.ValidatedImage("image/png", ".png", new byte[]{1, 2, 3}));

        assertThat(updated.logoUrl()).isEqualTo("/api/v1/auctions/" + PUBLIC_ID + "/teams/7/logo");
        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.owner().status()).isEqualTo(OwnerStatus.ACCEPTED);
        verify(blobStorage).delete("teams/10/7/old.jpg");
    }

    @Test
    void uploadAndReadLogoEnforceCheckOrderAndNotFound() {
        when(auctionGuard.lockForChange(PUBLIC_ID, AUCTIONEER_ID, ChangeScope.TEAMS)).thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(99L, AUCTION_ID)).thenReturn(Optional.empty());

        ImageUpload.ValidatedImage img = new ImageUpload.ValidatedImage("image/jpeg", ".jpg", new byte[]{1, 2});
        assertApiError(() -> service.uploadLogo(PUBLIC_ID, "abc", AUCTIONEER_ID, img), 404, "TEAM_NOT_FOUND");
        assertApiError(() -> service.uploadLogo(PUBLIC_ID, "0", AUCTIONEER_ID, img), 404, "TEAM_NOT_FOUND");
        assertApiError(() -> service.uploadLogo(PUBLIC_ID, "99", AUCTIONEER_ID, img), 404, "TEAM_NOT_FOUND");
        verifyNoInteractions(blobStorage);

        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(team(OwnerStatus.PENDING, null, 0L)))
                .thenReturn(Optional.of(teamWithLogo("teams/10/7/a.jpg", "image/jpeg", 0L)));
        when(blobStorage.get("teams/10/7/a.jpg"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(new StoredBlob("image/jpeg", new byte[]{9, 8})));

        assertApiError(() -> service.getLogo(PUBLIC_ID, "abc"), 404, "TEAM_NOT_FOUND");
        assertApiError(() -> service.getLogo(PUBLIC_ID, "99"), 404, "TEAM_NOT_FOUND");
        assertApiError(() -> service.getLogo(PUBLIC_ID, "7"), 404, "LOGO_NOT_FOUND");
        assertApiError(() -> service.getLogo(PUBLIC_ID, "7"), 404, "LOGO_NOT_FOUND");

        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(teamWithLogo("teams/10/7/a.jpg", "image/jpeg", 0L)));
        StoredBlob blob = service.getLogo(PUBLIC_ID, "7");
        assertThat(blob.contentType()).isEqualTo("image/jpeg");
        assertThat(blob.bytes()).containsExactly(9, 8);
    }

    @Test
    void acceptByTeamOwnerUpdatesStatusAndRespondedAtAndShowsMaskedPhone() {
        when(auctionGuard.lockForChange(PUBLIC_ID, OWNER1_ID, ChangeScope.TEAM_OWNER_RESPONSE))
                .thenReturn(draftAuction());
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(team(OwnerStatus.PENDING, null, 0L)))
                .thenReturn(Optional.of(team(OwnerStatus.ACCEPTED, NOW, 1L)));
        when(repository.updateOwnerResponse(7L, AUCTION_ID, OWNER1_ID, OwnerStatus.ACCEPTED, NOW)).thenReturn(1);
        when(userDirectory.findById(OWNER1_ID))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));

        TeamResponse response = service.respond(PUBLIC_ID, "7", OWNER1_ID, OwnerStatus.ACCEPTED);

        assertThat(response.owner().status()).isEqualTo(OwnerStatus.ACCEPTED);
        assertThat(response.owner().phoneMasked()).isEqualTo("98******10");
        assertThat(response.version()).isEqualTo(1L);
        verify(repository).updateOwnerResponse(7L, AUCTION_ID, OWNER1_ID, OwnerStatus.ACCEPTED, NOW);
    }

    @Test
    void sameAnswerAgainIsIdempotentWithVersionUnchanged() {
        when(auctionGuard.lockForChange(PUBLIC_ID, OWNER1_ID, ChangeScope.TEAM_OWNER_RESPONSE))
                .thenReturn(draftAuction());
        TeamRow rejected = team(OwnerStatus.REJECTED, NOW.minusSeconds(60), 3L);
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID)).thenReturn(Optional.of(rejected));
        when(repository.updateOwnerResponse(7L, AUCTION_ID, OWNER1_ID, OwnerStatus.REJECTED, NOW)).thenReturn(0);
        when(userDirectory.findById(OWNER1_ID))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));

        TeamResponse response = service.respond(PUBLIC_ID, "7", OWNER1_ID, OwnerStatus.REJECTED);

        assertThat(response.owner().status()).isEqualTo(OwnerStatus.REJECTED);
        assertThat(response.version()).isEqualTo(3L);
    }

    @Test
    void respondChecksTeamNotFoundBeforeNotTeamOwnerBeforeAuctionLocked() {
        AuctionRef live = new AuctionRef(AUCTION_ID, PUBLIC_ID, AUCTIONEER_ID, AuctionStatus.LIVE, 1_000L, 100_000L, 15);
        when(auctionGuard.lockForChange(eq(PUBLIC_ID), anyLong(), eq(ChangeScope.TEAM_OWNER_RESPONSE)))
                .thenReturn(live);
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(team(OwnerStatus.ACCEPTED, NOW, 1L)));

        // non-numeric and unknown team ids → 404 even for a non-owner and a LIVE auction
        assertApiError(() -> service.respond(PUBLIC_ID, "abc", OWNER2_ID, OwnerStatus.ACCEPTED), 404, "TEAM_NOT_FOUND");
        assertApiError(() -> service.respond(PUBLIC_ID, "0", OWNER2_ID, OwnerStatus.ACCEPTED), 404, "TEAM_NOT_FOUND");
        when(repository.findByIdAndAuctionId(99L, AUCTION_ID)).thenReturn(Optional.empty());
        assertApiError(() -> service.respond(PUBLIC_ID, "99", OWNER2_ID, OwnerStatus.ACCEPTED), 404, "TEAM_NOT_FOUND");
        // another user (auctioneer included) → 403 before the LIVE check
        assertApiError(() -> service.respond(PUBLIC_ID, "7", OWNER2_ID, OwnerStatus.REJECTED), 403, "NOT_TEAM_OWNER");
        assertApiError(() -> service.respond(PUBLIC_ID, "7", AUCTIONEER_ID, OwnerStatus.REJECTED), 403,
                "NOT_TEAM_OWNER");
        // the owner on a LIVE auction → 409
        assertApiError(() -> service.respond(PUBLIC_ID, "7", OWNER1_ID, OwnerStatus.REJECTED), 409, "AUCTION_LOCKED");

        verify(repository, never()).updateOwnerResponse(anyLong(), anyLong(), anyLong(), any(), any());
    }

    @Test
    void concurrentOwnerChangeOrDeleteDetectedOnReRead() {
        when(auctionGuard.lockForChange(PUBLIC_ID, OWNER1_ID, ChangeScope.TEAM_OWNER_RESPONSE))
                .thenReturn(draftAuction());
        TeamRow ownedByOwner2 = new TeamRow(7L, AUCTION_ID, "Royal Strikers", OWNER2_ID, OwnerStatus.PENDING,
                null, null, null, 0L, 0, 2L, NOW, NOW);
        when(repository.findByIdAndAuctionId(7L, AUCTION_ID))
                .thenReturn(Optional.of(team(OwnerStatus.PENDING, null, 1L)))
                .thenReturn(Optional.of(ownedByOwner2))
                .thenReturn(Optional.of(team(OwnerStatus.PENDING, null, 1L)))
                .thenReturn(Optional.empty());
        when(repository.updateOwnerResponse(7L, AUCTION_ID, OWNER1_ID, OwnerStatus.ACCEPTED, NOW)).thenReturn(0);

        assertApiError(() -> service.respond(PUBLIC_ID, "7", OWNER1_ID, OwnerStatus.ACCEPTED), 403, "NOT_TEAM_OWNER");
        assertApiError(() -> service.respond(PUBLIC_ID, "7", OWNER1_ID, OwnerStatus.ACCEPTED), 404, "TEAM_NOT_FOUND");
    }

    @Test
    void listAndGetIncludePurseOnlyInLiveAndCompleted() {
        TeamRow t1 = new TeamRow(1L, AUCTION_ID, "Hawks", OWNER1_ID, OwnerStatus.ACCEPTED, NOW,
                null, null, 25_000L, 2, 3L, NOW, NOW);
        when(repository.findByAuctionIdOrderByIdAsc(AUCTION_ID)).thenReturn(List.of(t1));
        when(repository.findByIdAndAuctionId(1L, AUCTION_ID)).thenReturn(Optional.of(t1));
        when(userDirectory.findByIds(Set.of(OWNER1_ID)))
                .thenReturn(Map.of(OWNER1_ID, new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));
        when(userDirectory.findById(OWNER1_ID))
                .thenReturn(Optional.of(new UserSummary(OWNER1_ID, "Ravi", "Kumar", "98******10")));

        // DRAFT omits purse
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(draftAuction());
        assertThat(service.list(PUBLIC_ID, null).get(0).purse()).isNull();
        assertThat(service.get(PUBLIC_ID, "1", null).purse()).isNull();

        // LIVE includes purse
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(
                new AuctionRef(AUCTION_ID, PUBLIC_ID, AUCTIONEER_ID, AuctionStatus.LIVE, 1_000L, 100_000L, 3));
        com.cricketauction.team.TeamPurse expectedPurse =
                new com.cricketauction.team.TeamPurse(100_000L, 25_000L, 75_000L, 2, 3);
        assertThat(service.list(PUBLIC_ID, null).get(0).purse()).isEqualTo(expectedPurse);
        assertThat(service.get(PUBLIC_ID, "1", null).purse()).isEqualTo(expectedPurse);

        // COMPLETED includes purse
        when(auctionDirectory.find(PUBLIC_ID)).thenReturn(
                new AuctionRef(AUCTION_ID, PUBLIC_ID, AUCTIONEER_ID, AuctionStatus.COMPLETED, 1_000L, 100_000L, 3));
        assertThat(service.list(PUBLIC_ID, null).get(0).purse()).isEqualTo(expectedPurse);
        assertThat(service.get(PUBLIC_ID, "1", null).purse()).isEqualTo(expectedPurse);
    }

    private static TeamRow team(OwnerStatus status, Instant respondedAt, long version) {
        return new TeamRow(7L, AUCTION_ID, "Royal Strikers", OWNER1_ID, status, respondedAt,
                null, null, 0L, 0, version, NOW, NOW);
    }

    private static TeamRow teamWithLogo(String logoKey, String contentType, long version) {
        return new TeamRow(7L, AUCTION_ID, "Royal Strikers", OWNER1_ID, OwnerStatus.ACCEPTED, NOW,
                logoKey, contentType, 0L, 0, version, NOW, NOW);
    }

    private static AuctionRef draftAuction() {
        return new AuctionRef(AUCTION_ID, PUBLIC_ID, AUCTIONEER_ID, AuctionStatus.DRAFT, 1_000L, 100_000L, 15);
    }

    private static void assertApiError(Runnable call, int expectedStatus, String expectedCode) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status().value()).isEqualTo(expectedStatus);
                    assertThat(api.errorCode()).isEqualTo(expectedCode);
                });
    }
}
