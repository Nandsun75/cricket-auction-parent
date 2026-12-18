package com.cricketauction.auction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cricketauction.auction.AuctionStatus;
import com.cricketauction.common.web.ApiException;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

@ExtendWith(MockitoExtension.class)
class AuctionImageServiceTest {

    private static final String PUBLIC_ID = "aB3dE5fG7hJ9";
    private static final long OWNER = 42L;
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    private static final byte[] WEBP = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', 'L'};

    @Mock
    AuctionRepository repository;
    @Mock
    BlobStorage blobStorage;

    private AuctionImageService service() {
        return new AuctionImageService(repository, blobStorage, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AuctionRow row(AuctionStatus status, long owner, String imageKey) {
        return new AuctionRow(1L, owner, "CPL", PUBLIC_ID, NOW, null, null, status, 1000L, 11, 15, 100L, 10L, 0L,
                NOW, NOW, null, imageKey);
    }

    @Test
    void uploadStoresImageAndReturnsVersionedUrl() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, null)));
        when(repository.updateImage(anyLong(), any(), eq("image/png"), any())).thenReturn(1);
        when(repository.findById(1L))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, "auctions/1/image/abc-123.png")));

        AuctionImageResponse response = service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "banner.png", "image/png", PNG));

        assertThat(response.imageUrl()).isEqualTo("/api/v1/auctions/" + PUBLIC_ID + "/image?v=abc-123");
        verify(blobStorage).put(any(), eq("image/png"), eq(PNG));
    }

    @Test
    void replacingChangesTheUrlAndStopsServingTheOldImage() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.LIVE, OWNER, "auctions/1/image/old.png")));
        when(repository.updateImage(anyLong(), any(), any(), any())).thenReturn(1);
        when(repository.findById(1L))
                .thenReturn(Optional.of(row(AuctionStatus.LIVE, OWNER, "auctions/1/image/new.webp")));

        AuctionImageResponse response = service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "b.webp", "image/webp", WEBP));

        assertThat(response.imageUrl()).endsWith("?v=new");
        verify(repository).updateImage(eq(1L), any(), eq("image/webp"), any());
        // no transaction is active in a plain unit test, so the old blob is deleted straight away
        verify(blobStorage).delete("auctions/1/image/old.png");
    }

    @Test
    void imageCanBeChangedInCompletedAuction() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.COMPLETED, OWNER, null)));
        when(repository.updateImage(anyLong(), any(), any(), any())).thenReturn(1);
        when(repository.findById(1L))
                .thenReturn(Optional.of(row(AuctionStatus.COMPLETED, OWNER, "auctions/1/image/x.png")));

        assertThat(service().upload(PUBLIC_ID, OWNER, new MockMultipartFile("file", "b.png", "image/png", PNG))
                .imageUrl()).isNotNull();
    }

    @Test
    void rejectsNonOwnerBeforeLookingAtTheFile() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, 99L, null)));

        assertThatThrownBy(() -> service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "b.png", "application/pdf", "%PDF-1.4".getBytes())))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.errorCode()).isEqualTo("NOT_AUCTION_OWNER");
                });
        verify(blobStorage, never()).put(any(), any(), any());
    }

    @Test
    void unknownAuctionIsNotFound() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "b.png", "image/png", PNG)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.errorCode()).isEqualTo("AUCTION_NOT_FOUND");
                });
    }

    @Test
    void rejectsPdfRenamedToPngWith415() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, null)));

        assertThatThrownBy(() -> service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "b.png", "image/png", "%PDF-1.4 hello".getBytes())))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
                    assertThat(e.errorCode()).isEqualTo("IMAGE_INVALID_TYPE");
                });
        verify(blobStorage, never()).put(any(), any(), any());
    }

    @Test
    void missingFilePartIs400ValidationFailed() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, null)));

        assertThatThrownBy(() -> service().upload(PUBLIC_ID, OWNER, null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.errorCode()).isEqualTo("VALIDATION_FAILED");
                });
    }

    @Test
    void rejectsEmptyFileWith415() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, null)));

        assertThatThrownBy(() -> service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "b.png", "image/png", new byte[0])))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.errorCode()).isEqualTo("IMAGE_INVALID_TYPE"));
    }

    @Test
    void rejectsSixMegabyteFileWith413AndAcceptsExactlyFiveMegabytes() {
        when(repository.findByPublicIdForUpdate(PUBLIC_ID))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, null)));
        byte[] six = new byte[6 * 1024 * 1024];
        System.arraycopy(PNG, 0, six, 0, PNG.length);

        assertThatThrownBy(() -> service().upload(PUBLIC_ID, OWNER,
                new MockMultipartFile("file", "b.png", "image/png", six)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(e.errorCode()).isEqualTo("IMAGE_TOO_LARGE");
                });

        byte[] exactly = Arrays.copyOf(PNG, 5_242_880);
        when(repository.updateImage(anyLong(), any(), any(), any())).thenReturn(1);
        when(repository.findById(1L))
                .thenReturn(Optional.of(row(AuctionStatus.DRAFT, OWNER, "auctions/1/image/k.png")));
        assertThat(service().upload(PUBLIC_ID, OWNER, new MockMultipartFile("file", "b.png", "image/png", exactly))
                .imageUrl()).isNotNull();
    }

    @Test
    void downloadReturnsStoredBlob() {
        when(repository.findImage(PUBLIC_ID)).thenReturn(Optional.of(new AuctionRepository.ImageRef("k")));
        when(blobStorage.get("k")).thenReturn(Optional.of(new StoredBlob("image/png", PNG)));

        assertThat(service().download(PUBLIC_ID).contentType()).isEqualTo("image/png");
    }

    @Test
    void downloadWithoutImageIs404ImageNotFound() {
        when(repository.findImage(PUBLIC_ID)).thenReturn(Optional.of(new AuctionRepository.ImageRef(null)));

        assertThatThrownBy(() -> service().download(PUBLIC_ID))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.errorCode()).isEqualTo("IMAGE_NOT_FOUND");
                });
    }

    @Test
    void downloadOfUnknownAuctionIs404AuctionNotFound() {
        when(repository.findImage(PUBLIC_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().download(PUBLIC_ID))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.errorCode()).isEqualTo("AUCTION_NOT_FOUND"));
    }

    @Test
    void rowWithoutImageHasNullUrl() {
        assertThat(row(AuctionStatus.DRAFT, OWNER, null).imageUrl()).isNull();
    }
}
