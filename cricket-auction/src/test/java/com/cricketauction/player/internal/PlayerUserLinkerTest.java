package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.UserDirectory;
import com.cricketauction.auth.UserRegistered;
import com.cricketauction.auth.UserSummary;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlayerUserLinkerTest {

    private static final long USER_ID = 77L;

    @Mock
    PlayerRepository repository;
    @Mock
    UserDirectory userDirectory;
    @Mock
    PlatformTransactionManager transactionManager;

    PlayerUserLinker linker;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        linker = new PlayerUserLinker(repository, userDirectory, transactionManager);
    }

    @Test
    void registeredIndianMobileResolvesToItsUser() {
        when(userDirectory.findByPhone("+919876500011"))
                .thenReturn(Optional.of(new UserSummary(USER_ID, "Virat", null, "98******11")));

        assertThat(linker.userIdFor("9876500011")).isEqualTo(USER_ID);
    }

    @Test
    void unregisteredNumberResolvesToNoUser() {
        when(userDirectory.findByPhone("+919876500022")).thenReturn(Optional.empty());

        assertThat(linker.userIdFor("9876500022")).isNull();
    }

    @Test
    void phonesThatAreNotIndianMobilesAreNeverLookedUp() {
        assertThat(linker.userIdFor(null)).isNull();
        assertThat(linker.userIdFor("98765")).isNull();
        assertThat(linker.userIdFor("0876500011")).isNull();
        assertThat(linker.userIdFor("5876500011")).isNull();

        verifyNoInteractions(userDirectory);
    }

    @Test
    void listenerRunsAfterTheRegistrationCommits() throws Exception {
        Method method = PlayerUserLinker.class.getDeclaredMethod("onUserRegistered", UserRegistered.class);

        assertThat(method.getAnnotation(TransactionalEventListener.class).phase())
                .isEqualTo(TransactionPhase.AFTER_COMMIT);
    }

    @Test
    void registrationLinksUnlinkedRowsInAuctionsOfEveryStatus() {
        // FEAT-032 BR-1: DRAFT, LIVE and COMPLETED auctions alike; no auction status is looked up any more
        when(repository.findUnlinkedAuctionIdsByPhone("9876500022")).thenReturn(List.of(1L, 2L, 3L));
        when(repository.linkUnlinked(List.of(1L, 2L, 3L), "9876500022", USER_ID)).thenReturn(3);

        linker.onUserRegistered(new UserRegistered(USER_ID, "+919876500022"));

        verify(repository).linkUnlinked(List.of(1L, 2L, 3L), "9876500022", USER_ID);
        verify(transactionManager).commit(any(TransactionStatus.class));
    }

    @Test
    void secondDeliveryFindsNothingLeftToLink() {
        when(repository.findUnlinkedAuctionIdsByPhone("9876500022")).thenReturn(List.of());

        linker.onUserRegistered(new UserRegistered(USER_ID, "+919876500022"));

        verify(repository, never()).linkUnlinked(anyCollection(), anyString(), anyLong());
    }

    @Test
    void numberWithoutTheIndianPrefixLinksNothing() {
        linker.onUserRegistered(new UserRegistered(USER_ID, "+449876500022"));
        linker.onUserRegistered(new UserRegistered(USER_ID, null));

        verifyNoInteractions(repository, transactionManager);
    }

    @Test
    void linkingFailureIsRolledBackAndNeverReachesTheRegistration() {
        when(repository.findUnlinkedAuctionIdsByPhone("9876500022"))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatCode(() -> linker.onUserRegistered(new UserRegistered(USER_ID, "+919876500022")))
                .doesNotThrowAnyException();
        verify(transactionManager).rollback(any(TransactionStatus.class));
    }

    @Test
    void commitFailureNeverReachesTheRegistration() {
        when(repository.findUnlinkedAuctionIdsByPhone("9876500022")).thenReturn(List.of(1L));
        doThrow(new TransactionSystemException("commit failed")).when(transactionManager).commit(any());

        assertThatCode(() -> linker.onUserRegistered(new UserRegistered(USER_ID, "+919876500022")))
                .doesNotThrowAnyException();
    }
}
