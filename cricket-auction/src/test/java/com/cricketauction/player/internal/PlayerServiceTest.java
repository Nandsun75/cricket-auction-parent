package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionDirectory;
import com.cricketauction.auction.AuctionGuard;
import com.cricketauction.auction.AuctionRef;
import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.auction.ChangeScope;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.player.PlayerMadeAvailable;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class PlayerServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

    @Mock
    PlayerRepository repository;
    @Mock
    AuctionGuard auctionGuard;
    @Mock
    AuctionDirectory auctionDirectory;
    @Mock
    BlobStorage blobStorage;
    @Mock
    PlayerUserLinker userLinker;
    @Mock
    ApplicationEventPublisher events;

    @Test
    void failedBlobUploadDoesNotUpdatePlayerRow() {
        PlayerService service = new PlayerService(
                repository, auctionGuard, auctionDirectory, blobStorage, userLinker,
                new PlayerProperties(1000), events, Clock.fixed(NOW, ZoneOffset.UTC));
        AuctionRef ref = new AuctionRef(1L, "aB3dE5fG7hJ9", 42L, AuctionStatus.DRAFT, 1_000L, 100_000L, 15);
        PlayerRow row = new PlayerRow(11L, 1L, "Rohit", "Sharma", PlayerRole.BATSMAN, null, 2_000L,
                PlayerStatus.AVAILABLE, null, null, null, null, null, 0L, NOW, NOW);

        when(auctionGuard.lockForChange("aB3dE5fG7hJ9", 42L, ChangeScope.PLAYERS)).thenReturn(ref);
        when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.of(row));
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BLOB_STORAGE_UNAVAILABLE", "down"))
                .when(blobStorage).put(anyString(), anyString(), any());

        assertThatThrownBy(() -> service.uploadPhoto("aB3dE5fG7hJ9", "11", 42L,
                new PlayerValidator.ValidatedPhoto("image/jpeg", ".jpg", new byte[]{1, 2, 3})))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo("BLOB_STORAGE_UNAVAILABLE");

        verify(repository, never()).updatePhotoAvailable(anyLong(), anyLong(), anyString(), anyString(), any());
    }

    @Test
    void addStoresTheUserLinkedToThePhone() {
        PlayerService service = service();
        PlayerValidator.ValidPlayer valid = new PlayerValidator.ValidPlayer(
                "Virat", null, PlayerRole.BATSMAN, "9876500011", null);
        when(auctionGuard.lockForAdd("aB3dE5fG7hJ9", 42L, ChangeScope.PLAYERS)).thenReturn(ref());
        when(userLinker.userIdFor("9876500011")).thenReturn(77L);
        when(repository.insert(1L, valid, 77L, NOW)).thenReturn(11L);
        when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.of(row("9876500011")));

        PlayerResponse response = service.create("aB3dE5fG7hJ9", 42L, valid);

        assertThat(response).isInstanceOf(PlayerResponse.Owner.class);
        verify(repository).insert(1L, valid, 77L, NOW);
    }

    @Test
    void addWithoutARegisteredUserStoresNoLinkAndStillSaves() {
        PlayerService service = service();
        PlayerValidator.ValidPlayer valid = new PlayerValidator.ValidPlayer(
                "Rahul", null, PlayerRole.BOWLER, "9876500022", null);
        when(auctionGuard.lockForAdd("aB3dE5fG7hJ9", 42L, ChangeScope.PLAYERS)).thenReturn(ref());
        when(userLinker.userIdFor("9876500022")).thenReturn(null);
        when(repository.insert(1L, valid, null, NOW)).thenReturn(12L);
        when(repository.findByAuctionAndId(1L, 12L)).thenReturn(Optional.of(row("9876500022")));

        service.create("aB3dE5fG7hJ9", 42L, valid);

        verify(repository).insert(1L, valid, null, NOW);
    }

    @Test
    void editRechecksTheLinkForTheSavedPhone() {
        PlayerService service = service();
        PlayerValidator.ValidPlayer valid = new PlayerValidator.ValidPlayer(
                "Virat", null, PlayerRole.BATSMAN, null, null);
        when(auctionGuard.lockForChange("aB3dE5fG7hJ9", 42L, ChangeScope.PLAYERS)).thenReturn(ref());
        when(userLinker.userIdFor(null)).thenReturn(null);
        when(repository.updateAvailable(1L, 11L, 3L, valid, null, NOW)).thenReturn(1);
        when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.of(row(null)));

        service.update("aB3dE5fG7hJ9", "11", 42L, new PlayerValidator.ValidUpdate(valid, 3L));

        verify(repository).updateAvailable(eq(1L), eq(11L), eq(3L), eq(valid), eq(null), eq(NOW));
    }

    @Test
    void editToARegisteredPhoneLinksThatUser() {
        PlayerService service = service();
        PlayerValidator.ValidPlayer valid = new PlayerValidator.ValidPlayer(
                "Virat", null, PlayerRole.BATSMAN, "9876500011", null);
        when(auctionGuard.lockForChange("aB3dE5fG7hJ9", 42L, ChangeScope.PLAYERS)).thenReturn(ref());
        when(userLinker.userIdFor("9876500011")).thenReturn(77L);
        when(repository.updateAvailable(1L, 11L, 0L, valid, 77L, NOW)).thenReturn(1);
        when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.of(row("9876500011")));

        service.update("aB3dE5fG7hJ9", "11", 42L, new PlayerValidator.ValidUpdate(valid, 0L));

        verify(repository).updateAvailable(1L, 11L, 0L, valid, 77L, NOW);
    }

    @Test
    void makeAvailableTransitionsUnsoldAndPublishesEvent() {
        PlayerService service = service();
        AuctionRef live = new AuctionRef(1L, "aB3dE5fG7hJ9", 42L, AuctionStatus.LIVE, 1_000L, 100_000L, 15);
        PlayerRow updated = new PlayerRow(11L, 1L, "Virat", null, PlayerRole.BATSMAN, "9876500011", 2_000L,
                PlayerStatus.AVAILABLE, null, null, null, null, null, 2L, NOW, NOW);
        when(auctionGuard.lockForChange("aB3dE5fG7hJ9", 42L, ChangeScope.LOTS)).thenReturn(live);
        when(repository.makeAvailable(1L, 11L, NOW)).thenReturn(1);
        when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.of(updated));

        PlayerResponse response = service.makeAvailable("aB3dE5fG7hJ9", "11", 42L);

        assertThat(response).isInstanceOf(PlayerResponse.Owner.class);
        PlayerResponse.Owner owner = (PlayerResponse.Owner) response;
        assertThat(owner.status()).isEqualTo(PlayerStatus.AVAILABLE);
        assertThat(owner.version()).isEqualTo(2L);
        assertThat(owner.basePrice()).isEqualTo(2_000L);
        verify(events).publishEvent(new PlayerMadeAvailable(1L, 11L));
    }

    @Test
    void makeAvailableChecksAuctionGuardBeforeValidatingPlayerId() {
        PlayerService service = service();
        AuctionRef live = new AuctionRef(1L, "aB3dE5fG7hJ9", 42L, AuctionStatus.LIVE, 1_000L, 100_000L, 15);
        when(auctionGuard.lockForChange("aB3dE5fG7hJ9", 42L, ChangeScope.LOTS)).thenReturn(live);

        assertThatThrownBy(() -> service.makeAvailable("aB3dE5fG7hJ9", "abc", 42L))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo("PLAYER_NOT_FOUND");
        assertThatThrownBy(() -> service.makeAvailable("aB3dE5fG7hJ9", "0", 42L))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo("PLAYER_NOT_FOUND");

        verify(repository, never()).makeAvailable(anyLong(), anyLong(), any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void makeAvailableRejectsNonUnsoldOrMissingPlayerWithoutEvent() {
        PlayerService service = service();
        AuctionRef live = new AuctionRef(1L, "aB3dE5fG7hJ9", 42L, AuctionStatus.LIVE, 1_000L, 100_000L, 15);
        when(auctionGuard.lockForChange("aB3dE5fG7hJ9", 42L, ChangeScope.LOTS)).thenReturn(live);
        when(repository.makeAvailable(1L, 11L, NOW)).thenReturn(0);

        for (PlayerStatus nonUnsold : new PlayerStatus[]{
                PlayerStatus.AVAILABLE, PlayerStatus.IN_BIDDING, PlayerStatus.SOLD}) {
            PlayerRow current = new PlayerRow(11L, 1L, "Virat", null, PlayerRole.BATSMAN, null, null,
                    nonUnsold, null, null, null, null, null, 1L, NOW, NOW);
            when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.of(current));

            assertThatThrownBy(() -> service.makeAvailable("aB3dE5fG7hJ9", "11", 42L))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(api.errorCode()).isEqualTo("PLAYER_NOT_UNSOLD");
                    });
        }

        when(repository.findByAuctionAndId(1L, 11L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.makeAvailable("aB3dE5fG7hJ9", "11", 42L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(api.errorCode()).isEqualTo("PLAYER_NOT_FOUND");
                });

        verify(events, never()).publishEvent(any());
    }

    private PlayerService service() {
        return new PlayerService(repository, auctionGuard, auctionDirectory, blobStorage, userLinker,
                new PlayerProperties(1000), events, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AuctionRef ref() {
        return new AuctionRef(1L, "aB3dE5fG7hJ9", 42L, AuctionStatus.DRAFT, 1_000L, 100_000L, 15);
    }

    private static PlayerRow row(String phone) {
        return new PlayerRow(11L, 1L, "Virat", null, PlayerRole.BATSMAN, phone, null,
                PlayerStatus.AVAILABLE, null, null, null, null, null, 1L, NOW, NOW);
    }
}
