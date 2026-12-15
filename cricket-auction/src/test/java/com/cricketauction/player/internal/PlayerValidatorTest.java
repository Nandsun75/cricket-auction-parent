package com.cricketauction.player.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.web.ApiException;
import com.cricketauction.player.PlayerRole;
import com.cricketauction.player.PlayerStatus;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

class PlayerValidatorTest {

    @Test
    void validatesCreateTrimsNamesAndNormalizesBlankLastNameAndPhone() {
        PlayerValidator.ValidPlayer valid = PlayerValidator.validateCreate(new CreatePlayerRequest(
                "  Rohit  ", "   ", "BATSMAN", "", 2_000));
        assertThat(valid.firstName()).isEqualTo("Rohit");
        assertThat(valid.lastName()).isNull();
        assertThat(valid.role()).isEqualTo(PlayerRole.BATSMAN);
        assertThat(valid.phone()).isNull();
        assertThat(valid.basePrice()).isEqualTo(2_000L);

        // Exactly 30 chars with surrounding whitespace
        String thirty = "A".repeat(30);
        PlayerValidator.ValidPlayer maxNames = PlayerValidator.validateCreate(new CreatePlayerRequest(
                " " + thirty + " ", " " + thirty + " ", "WICKET_KEEPER", "1", null));
        assertThat(maxNames.firstName()).isEqualTo(thirty);
        assertThat(maxNames.lastName()).isEqualTo(thirty);
        assertThat(maxNames.phone()).isEqualTo("1");
        assertThat(maxNames.basePrice()).isNull();
    }

    @Test
    void rejectsInvalidFirstNameLastNameAndRole() {
        for (Object badFirst : new Object[]{null, "", "   ", "A".repeat(31), 123}) {
            assertFieldError(
                    () -> PlayerValidator.validateCreate(
                            new CreatePlayerRequest(badFirst, null, "BATSMAN", null, null)),
                    "firstName");
        }
        for (Object badLast : new Object[]{"A".repeat(31), 42}) {
            assertFieldError(
                    () -> PlayerValidator.validateCreate(
                            new CreatePlayerRequest("Rohit", badLast, "BATSMAN", null, null)),
                    "lastName");
        }
        for (Object badRole : new Object[]{null, "", "batsman", "All-rounder", "KEEPER", 1}) {
            assertFieldError(
                    () -> PlayerValidator.validateCreate(
                            new CreatePlayerRequest("Rohit", null, badRole, null, null)),
                    "role");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRUE", "false", " True ", "12345", "007", "1,000", "12.5", "+91 98765", "-5"})
    void refusesNamesThatAreTrueFalseOrNumbersOnAddAndEdit(String raw) {
        assertFieldMessage(() -> PlayerValidator.validateCreate(
                new CreatePlayerRequest(raw, null, "BATSMAN", null, null)), "firstName", PlayerValidator.NOT_A_NAME);
        assertFieldMessage(() -> PlayerValidator.validateCreate(
                new CreatePlayerRequest("Virat", raw, "BATSMAN", null, null)), "lastName", PlayerValidator.NOT_A_NAME);
        assertFieldMessage(() -> PlayerValidator.validateUpdate(
                new UpdatePlayerRequest(raw, null, "BATSMAN", null, null, 0)), "firstName", PlayerValidator.NOT_A_NAME);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2Pac", "7 Sharma", " 0x", "9th"})
    void refusesNamesStartingWithADigitOnAddAndEdit(String raw) {
        String message = "must not start with a number";
        assertFieldMessage(() -> PlayerValidator.validateCreate(
                new CreatePlayerRequest(raw, null, "BATSMAN", null, null)), "firstName", message);
        assertFieldMessage(() -> PlayerValidator.validateCreate(
                new CreatePlayerRequest("Virat", raw, "BATSMAN", null, null)), "lastName", message);
        assertFieldMessage(() -> PlayerValidator.validateUpdate(
                new UpdatePlayerRequest("Virat", raw, "BATSMAN", null, null, 0)), "lastName", message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rohit2", "Trueman", "True Blue", "Falsetto", "A1", "R 2"})
    void acceptsNamesWithALetterFirst(String raw) {
        PlayerValidator.ValidPlayer valid = PlayerValidator.validateCreate(
                new CreatePlayerRequest(raw, raw, "BATSMAN", null, null));
        assertThat(valid.firstName()).isEqualTo(raw);
        assertThat(valid.lastName()).isEqualTo(raw);
    }

    @Test
    void rejectsInvalidPhoneAndNonRoundOrNonIntegerBasePrice() {
        for (Object badPhone : new Object[]{"+919876543210", "98765 43210", "98765-43210", "98765432101", 9876543210L}) {
            assertFieldError(
                    () -> PlayerValidator.validateCreate(
                            new CreatePlayerRequest("Rohit", null, "BOWLER", badPhone, null)),
                    "phone");
        }
        for (Object badBasePrice : new Object[]{0, -1000, "2000", 2000.5d, 2500, 1500}) {
            assertFieldError(
                    () -> PlayerValidator.validateCreate(
                            new CreatePlayerRequest("Rohit", null, "BOWLER", null, badBasePrice)),
                    "basePrice");
        }
    }

    @Test
    void validatesBasePriceRangeAgainstMinBidAndBudget() {
        PlayerValidator.validateBasePriceRange(null, 1_000L, 100_000L);
        PlayerValidator.validateBasePriceRange(1_000L, 1_000L, 100_000L);
        PlayerValidator.validateBasePriceRange(100_000L, 1_000L, 100_000L);

        assertThatThrownBy(() -> PlayerValidator.validateBasePriceRange(900L, 1_000L, 100_000L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> fields = (List<Map<String, String>>) api.properties().get("fieldErrors");
                    assertThat(fields).hasSize(1);
                    assertThat(fields.get(0).get("field")).isEqualTo("basePrice");
                    assertThat(fields.get(0).get("message")).contains("1,000");
                });

        assertThatThrownBy(() -> PlayerValidator.validateBasePriceRange(200_000L, 1_000L, 100_000L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> fields = (List<Map<String, String>>) api.properties().get("fieldErrors");
                    assertThat(fields.get(0).get("field")).isEqualTo("basePrice");
                    assertThat(fields.get(0).get("message")).contains("100,000");
                });
    }

    @Test
    void validatesUpdateVersionAndListQuery() {
        assertFieldError(
                () -> PlayerValidator.validateUpdate(
                        new UpdatePlayerRequest("Rohit", null, "BATSMAN", null, null, null)),
                "version");
        assertFieldError(
                () -> PlayerValidator.validateUpdate(
                        new UpdatePlayerRequest("Rohit", null, "BATSMAN", null, null, -1)),
                "version");
        assertFieldError(
                () -> PlayerValidator.validateUpdate(
                        new UpdatePlayerRequest("Rohit", null, "BATSMAN", null, null, "0")),
                "version");

        PlayerValidator.ListQuery query = PlayerValidator.validateListQuery(
                new String[]{"AVAILABLE", "IN_BIDDING"}, "12");
        assertThat(query.statuses()).containsExactlyInAnyOrder(PlayerStatus.AVAILABLE, PlayerStatus.IN_BIDDING);
        assertThat(query.soldTeamId()).isEqualTo(12L);

        assertFieldError(() -> PlayerValidator.validateListQuery(new String[]{"available"}, null), "status");
        assertFieldError(() -> PlayerValidator.validateListQuery(null, "0"), "soldTeamId");
        assertFieldError(() -> PlayerValidator.validateListQuery(null, "abc"), "soldTeamId");
        assertFieldError(() -> PlayerValidator.validateListQuery(null, "-1"), "soldTeamId");
    }

    @Test
    void validatesResultsPageDefaultsBoundariesAndInvalidInputs() {
        PlayerValidator.PageQuery defaults = PlayerValidator.validateResultsPage(null, null);
        assertThat(defaults.page()).isEqualTo(0);
        assertThat(defaults.size()).isEqualTo(20);

        PlayerValidator.PageQuery bounds = PlayerValidator.validateResultsPage("0", "1");
        assertThat(bounds.page()).isEqualTo(0);
        assertThat(bounds.size()).isEqualTo(1);

        PlayerValidator.PageQuery maxBounds = PlayerValidator.validateResultsPage("5", "100");
        assertThat(maxBounds.page()).isEqualTo(5);
        assertThat(maxBounds.size()).isEqualTo(100);

        for (String badPage : new String[]{"-1", "x", "", "1.5", "+1", "99999999999"}) {
            assertFieldError(() -> PlayerValidator.validateResultsPage(badPage, null), "page");
        }
        for (String badSize : new String[]{"0", "101", "-5", "x", "", "10.5", "99999999999"}) {
            assertFieldError(() -> PlayerValidator.validateResultsPage(null, badSize), "size");
        }

        assertThatThrownBy(() -> PlayerValidator.validateResultsPage("-1", "101"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> fields =
                            (List<Map<String, String>>) ((ApiException) e).properties().get("fieldErrors");
                    assertThat(fields).extracting(m -> m.get("field")).containsExactlyInAnyOrder("page", "size");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc", "", "99999999999999999999999"})
    void parsePositiveIdRejectsNonPositiveOrMalformedIds(String raw) {
        assertThat(PlayerValidator.parsePositiveId(raw)).isNull();
    }

    @Test
    void validatesPhotoMagicBytesAndBoundaries() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00};

        assertThat(PlayerValidator.validatePhoto(
                new MockMultipartFile("file", "x.bin", "application/octet-stream", jpeg)).contentType())
                .isEqualTo("image/jpeg");
        assertThat(PlayerValidator.validatePhoto(
                new MockMultipartFile("file", "x.jpg", "image/jpeg", png)).contentType())
                .isEqualTo("image/png");

        // Exact 5 MB boundary succeeds
        byte[] exactCap = new byte[(int) PlayerValidator.MAX_PHOTO_BYTES];
        exactCap[0] = (byte) 0xFF;
        exactCap[1] = (byte) 0xD8;
        exactCap[2] = (byte) 0xFF;
        assertThat(PlayerValidator.validatePhoto(
                new MockMultipartFile("file", "big.jpg", "image/jpeg", exactCap)).bytes())
                .hasSize((int) PlayerValidator.MAX_PHOTO_BYTES);

        // 5 MB + 1 byte -> 413 PHOTO_TOO_LARGE
        byte[] overCap = new byte[(int) PlayerValidator.MAX_PHOTO_BYTES + 1];
        overCap[0] = (byte) 0xFF;
        overCap[1] = (byte) 0xD8;
        overCap[2] = (byte) 0xFF;
        assertThatThrownBy(() -> PlayerValidator.validatePhoto(
                new MockMultipartFile("file", "too-big.jpg", "image/jpeg", overCap)))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(api.errorCode()).isEqualTo("PHOTO_TOO_LARGE");
                });

        // Empty, PDF renamed .jpg, GIF -> 400 PHOTO_INVALID_TYPE
        for (byte[] badBytes : new byte[][]{
                new byte[0],
                "%PDF-1.4".getBytes(),
                "GIF89a...".getBytes()
        }) {
            assertThatThrownBy(() -> PlayerValidator.validatePhoto(
                    new MockMultipartFile("file", "photo.jpg", "image/jpeg", badBytes)))
                    .isInstanceOf(ApiException.class)
                    .extracting("errorCode").isEqualTo("PHOTO_INVALID_TYPE");
        }

        assertFieldError(() -> PlayerValidator.validatePhoto(null), "file");
    }

    private static void assertFieldMessage(Runnable action, String field, String message) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> fields =
                            (List<Map<String, String>>) ((ApiException) e).properties().get("fieldErrors");
                    assertThat(fields).containsExactly(Map.of("field", field, "message", message));
                });
    }

    private static void assertFieldError(Runnable action, String field) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> fields = (List<Map<String, String>>) api.properties().get("fieldErrors");
                    assertThat(fields).anyMatch(m -> field.equals(m.get("field")));
                });
    }
}
