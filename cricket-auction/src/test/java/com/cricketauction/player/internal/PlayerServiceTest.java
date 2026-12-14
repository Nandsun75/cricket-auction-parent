package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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

    @Test
    void failedBlobUploadDoesNotUpdatePlayerRow() {
        PlayerService service = new PlayerService(
                repository, auctionGuard, auctionDirectory, blobStorage,
                new PlayerProperties(1000), Clock.fixed(NOW, ZoneOffset.UTC));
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
}
