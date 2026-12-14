package com.cricketauction.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cricketauction.auth.UserSummary;
import com.cricketauction.common.web.ApiException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@ExtendWith(MockitoExtension.class)
class UserDirectoryServiceTest {

    @Mock
    UserRepository users;

    private UserDirectoryService service;

    @BeforeEach
    void setUp() {
        service = new UserDirectoryService(users);
    }

    @Test
    void lookupReturnsNamesWhenRegistered() {
        when(users.findByPhone("+919876500001"))
                .thenReturn(Optional.of(new UserSummary(11L, "Ravi", "Kumar", "98******01")));

        UserLookupResponse response = service.lookupByPhone("+919876500001");

        assertThat(response).isEqualTo(new UserLookupResponse("Ravi", "Kumar"));
    }

    @Test
    void lookupReturnsNullLastNameWhenAccountHasNone() {
        when(users.findByPhone("+919876500002"))
                .thenReturn(Optional.of(new UserSummary(12L, "Suresh", null, "98******02")));

        UserLookupResponse response = service.lookupByPhone("+919876500002");

        assertThat(response).isEqualTo(new UserLookupResponse("Suresh", null));
    }

    @Test
    void lookupThrows404PhoneNotRegisteredWhenAbsent() {
        when(users.findByPhone("+919876500099")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.lookupByPhone("+919876500099"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.errorCode()).isEqualTo("PHONE_NOT_REGISTERED");
                    assertThat(e.getMessage()).isEqualTo("No registered user has this mobile number.");
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void findByPhoneReturnsEmptyForNullOrBlankWithoutQuerying(String phone) {
        assertThat(service.findByPhone(phone)).isEmpty();
        verifyNoInteractions(users);
    }

    @Test
    void findByPhoneDelegatesToRepository() {
        UserSummary summary = new UserSummary(7L, "Ravi", "Kumar", "98******10");
        when(users.findByPhone("+919876543210")).thenReturn(Optional.of(summary));

        assertThat(service.findByPhone("+919876543210")).contains(summary);
    }

    @Test
    void findByIdDelegatesToRepository() {
        UserSummary summary = new UserSummary(7L, "Ravi", "Kumar", "98******10");
        when(users.findById(7L)).thenReturn(Optional.of(summary));

        assertThat(service.findById(7L)).contains(summary);
    }

    @Test
    void findByIdsReturnsEmptyMapForNullOrEmptyWithoutQuerying() {
        assertThat(service.findByIds(null)).isEmpty();
        assertThat(service.findByIds(List.of())).isEmpty();
        verifyNoInteractions(users);
    }

    @Test
    void findByIdsReturnsUnmodifiableMapKeyedById() {
        UserSummary ravi = new UserSummary(1L, "Ravi", "Kumar", "98******01");
        UserSummary suresh = new UserSummary(2L, "Suresh", null, "98******02");
        when(users.findByIds(List.of(1L, 2L, 99L))).thenReturn(List.of(ravi, suresh));

        Map<Long, UserSummary> result = service.findByIds(List.of(1L, 2L, 99L));

        assertThat(result).containsOnly(Map.entry(1L, ravi), Map.entry(2L, suresh));
        assertThatThrownBy(() -> result.put(3L, ravi)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void maskPhoneKeepsFirstTwoAndLastTwoLocalDigits() {
        assertThat(UserRepository.maskPhone("+919876543210")).isEqualTo("98******10");
        assertThat(UserRepository.maskPhone("+916000000099")).isEqualTo("60******99");
        assertThat(UserRepository.maskPhone(null)).isNull();
    }
}
