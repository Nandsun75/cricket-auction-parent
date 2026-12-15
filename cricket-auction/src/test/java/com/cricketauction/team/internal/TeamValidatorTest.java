package com.cricketauction.team.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.common.validation.ImageUpload;
import com.cricketauction.common.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

class TeamValidatorTest {

    @Test
    void createTrimsValidNameAndKeeps50Chars() {
        String fifty = "A".repeat(50);
        TeamValidator.ValidTeam valid = TeamValidator.validateCreate(
                new TeamRequest("  " + fifty + "  ", "9876543210"));
        assertThat(valid.name()).isEqualTo(fifty);
        assertThat(valid.ownerPhone()).isEqualTo("9876543210");
        assertThat(valid.ownerPhoneE164()).isEqualTo("+919876543210");
    }

    @Test
    void createRejectsInvalidNames() {
        for (Object badName : new Object[] {null, "", "   ", "A".repeat(51), 123, Boolean.TRUE}) {
            assertFieldError(() -> TeamValidator.validateCreate(new TeamRequest(badName, "9876543210")), "name");
        }
    }

    @Test
    void createRejectsInvalidOwnerPhonesWithoutTrimming() {
        for (Object badPhone : new Object[] {
            null, "", "+919876543210", "98765 43210", " 9876543210", "987654321",
            "98765432101", "5876543210", 9876543210L
        }) {
            assertFieldError(() -> TeamValidator.validateCreate(new TeamRequest("Hawks", badPhone)), "ownerPhone");
        }
    }

    @Test
    void updateRejectsInvalidVersionValues() {
        for (Object badVersion : new Object[] {null, -1, -1L, "0", 1.5, Boolean.TRUE}) {
            assertFieldError(
                    () -> TeamValidator.validateUpdate(new UpdateTeamRequest("Hawks", "9876543210", badVersion)),
                    "version");
        }
        TeamValidator.ValidUpdate valid = TeamValidator.validateUpdate(
                new UpdateTeamRequest("Hawks", "9876543210", 0));
        assertThat(valid.version()).isZero();
    }

    @Test
    void parsePositiveTeamIdAcceptsOnlyPositiveWholeNumbers() {
        assertThat(TeamValidator.parsePositiveTeamId("1")).hasValue(1L);
        assertThat(TeamValidator.parsePositiveTeamId("42")).hasValue(42L);
        assertThat(TeamValidator.parsePositiveTeamId(null)).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("0")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("01")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("-5")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("abc")).isEmpty();
        assertThat(TeamValidator.parsePositiveTeamId("99999999999999999999")).isEmpty();
    }

    @Test
    void validateLogoSniffsMagicBytesAndEnforces5MbCap() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01};

        ImageUpload.ValidatedImage jpgResult = TeamValidator.validateLogo(
                new MockMultipartFile("file", "logo.bin", "application/octet-stream", jpeg));
        assertThat(jpgResult.contentType()).isEqualTo("image/jpeg");
        assertThat(jpgResult.extension()).isEqualTo(".jpg");

        ImageUpload.ValidatedImage pngResult = TeamValidator.validateLogo(
                new MockMultipartFile("file", "logo.jpg", "image/jpeg", png));
        assertThat(pngResult.contentType()).isEqualTo("image/png");
        assertThat(pngResult.extension()).isEqualTo(".png");

        byte[] exactCap = new byte[(int) TeamValidator.MAX_LOGO_BYTES];
        exactCap[0] = (byte) 0xFF;
        exactCap[1] = (byte) 0xD8;
        exactCap[2] = (byte) 0xFF;
        assertThat(TeamValidator.validateLogo(
                new MockMultipartFile("file", "cap.jpg", "image/jpeg", exactCap)).bytes())
                .hasSize((int) TeamValidator.MAX_LOGO_BYTES);

        byte[] overCap = new byte[(int) TeamValidator.MAX_LOGO_BYTES + 1];
        overCap[0] = (byte) 0xFF;
        overCap[1] = (byte) 0xD8;
        overCap[2] = (byte) 0xFF;
        assertThatThrownBy(() -> TeamValidator.validateLogo(
                new MockMultipartFile("file", "over.jpg", "image/jpeg", overCap)))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(api.errorCode()).isEqualTo("LOGO_TOO_LARGE");
                });

        for (byte[] badBytes : new byte[][]{
                new byte[0],
                "%PDF-1.4".getBytes(StandardCharsets.UTF_8),
                "GIF89a...".getBytes(StandardCharsets.UTF_8),
                "RIFF....WEBP".getBytes(StandardCharsets.UTF_8)
        }) {
            assertThatThrownBy(() -> TeamValidator.validateLogo(
                    new MockMultipartFile("file", "logo.png", "image/png", badBytes)))
                    .isInstanceOf(ApiException.class)
                    .satisfies(e -> {
                        ApiException api = (ApiException) e;
                        assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(api.errorCode()).isEqualTo("LOGO_INVALID_TYPE");
                    });
        }

        assertFieldError(() -> TeamValidator.validateLogo(null), "file");
    }

    @SuppressWarnings("unchecked")
    private static void assertFieldError(Runnable call, String expectedField) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException api = (ApiException) e;
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.errorCode()).isEqualTo("VALIDATION_FAILED");
                    List<Map<String, String>> fieldErrors =
                            (List<Map<String, String>>) api.properties().get("fieldErrors");
                    assertThat(fieldErrors).extracting(m -> m.get("field")).contains(expectedField);
                });
    }
}
