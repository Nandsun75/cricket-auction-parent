package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.ChosenPutUp;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

/** FEAT-024: {@link DefaultPlayerLots#putUp(long, long)} outcomes. */
@ExtendWith(MockitoExtension.class)
class DefaultPlayerLotsTest {

    private static final long AUCTION_ID = 10L;
    private static final long PLAYER_ID = 41L;
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00.123456789Z");
    private static final Instant NOW_MICROS = Instant.parse("2026-12-18T10:00:00.123456Z");

    @Mock
    PlayerRepository repository;

    DefaultPlayerLots lots;

    @BeforeEach
    void setUp() {
        lots = new DefaultPlayerLots(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void putsUpTheChosenAvailablePlayer() {
        when(repository.putUpChosen(AUCTION_ID, PLAYER_ID, NOW_MICROS))
                .thenReturn(Optional.of(row(PlayerStatus.IN_BIDDING)));

        ChosenPutUp result = lots.putUp(AUCTION_ID, PLAYER_ID);

        assertThat(result).isInstanceOfSatisfying(ChosenPutUp.PutUp.class, put -> {
            assertThat(put.player().id()).isEqualTo(PLAYER_ID);
            assertThat(put.player().status()).isEqualTo(PlayerStatus.IN_BIDDING);
        });
        verify(repository, never()).findByAuctionAndId(anyLong(), anyLong());
    }

    @Test
    void reportsNotFoundWhenThePlayerIsNotInThisAuction() {
        when(repository.putUpChosen(AUCTION_ID, PLAYER_ID, NOW_MICROS)).thenReturn(Optional.empty());
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER_ID)).thenReturn(Optional.empty());

        assertThat(lots.putUp(AUCTION_ID, PLAYER_ID)).isInstanceOf(ChosenPutUp.NotFound.class);
    }

    @Test
    void reportsNotFoundForNonPositiveIdsWithoutTouchingTheDatabase() {
        assertThat(lots.putUp(AUCTION_ID, 0L)).isInstanceOf(ChosenPutUp.NotFound.class);
        assertThat(lots.putUp(AUCTION_ID, -5L)).isInstanceOf(ChosenPutUp.NotFound.class);
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @EnumSource(value = PlayerStatus.class, names = {"IN_BIDDING", "SOLD", "UNSOLD"})
    void reportsNotAvailableWithTheCurrentStatus(PlayerStatus status) {
        when(repository.putUpChosen(AUCTION_ID, PLAYER_ID, NOW_MICROS)).thenReturn(Optional.empty());
        when(repository.findByAuctionAndId(AUCTION_ID, PLAYER_ID)).thenReturn(Optional.of(row(status)));

        assertThat(lots.putUp(AUCTION_ID, PLAYER_ID)).isEqualTo(new ChosenPutUp.NotAvailable(status));
    }

    @Test
    void mapsASecondInBiddingPlayerToLotAlreadyOpen() {
        when(repository.putUpChosen(AUCTION_ID, PLAYER_ID, NOW_MICROS))
                .thenThrow(new DuplicateKeyException("player_player_one_in_bidding"));

        assertThatThrownBy(() -> lots.putUp(AUCTION_ID, PLAYER_ID))
                .isInstanceOfSatisfying(ApiException.class, api -> {
                    assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.errorCode()).isEqualTo("LOT_ALREADY_OPEN");
                });
    }

    private static PlayerRow row(PlayerStatus status) {
        return new PlayerRow(PLAYER_ID, AUCTION_ID, "Rohit", "Sharma", PlayerRole.BATSMAN, null, 2_000L,
                status, null, null, null, null, null, 1L, NOW_MICROS, NOW_MICROS);
    }
}
