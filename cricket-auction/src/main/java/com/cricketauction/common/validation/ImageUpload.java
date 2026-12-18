package com.cricketauction.common.validation;

import com.cricketauction.common.web.ApiException;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

/**
 * Shared multipart image upload validation (JPEG / PNG magic-byte sniffing, 5 MB limit) used by
 * player photos and team logos (FEAT-004, FEAT-014).
 */
public final class ImageUpload {

    public static final long MAX_BYTES = 5_242_880L;

    private static final byte[] PNG_MAGIC = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    public record ValidatedImage(String contentType, String extension, byte[] bytes) {
    }

    private ImageUpload() {
    }

    public static ValidatedImage validate(
            MultipartFile file,
            String tooLargeCode,
            String tooLargeMessage,
            String invalidTypeCode,
            String invalidTypeMessage) {
        return validate(file, tooLargeCode, tooLargeMessage, invalidTypeCode, invalidTypeMessage,
                HttpStatus.BAD_REQUEST, false);
    }

    /**
     * Same checks with a chosen status for the invalid-type error and optional WebP acceptance
     * (auction image, FEAT-025: 415 {@code IMAGE_INVALID_TYPE}, PNG / JPEG / WebP).
     */
    public static ValidatedImage validate(
            MultipartFile file,
            String tooLargeCode,
            String tooLargeMessage,
            String invalidTypeCode,
            String invalidTypeMessage,
            HttpStatus invalidTypeStatus,
            boolean allowWebp) {
        if (file == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.")
                    .withProperty("fieldErrors", List.of(Map.of("field", "file", "message", "is required")));
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, tooLargeCode, tooLargeMessage);
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ApiException(invalidTypeStatus, invalidTypeCode, invalidTypeMessage);
        }
        if (bytes.length > MAX_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, tooLargeCode, tooLargeMessage);
        }
        if (isJpeg(bytes)) {
            return new ValidatedImage("image/jpeg", ".jpg", bytes);
        }
        if (isPng(bytes)) {
            return new ValidatedImage("image/png", ".png", bytes);
        }
        if (allowWebp && isWebp(bytes)) {
            return new ValidatedImage("image/webp", ".webp", bytes);
        }
        throw new ApiException(invalidTypeStatus, invalidTypeCode, invalidTypeMessage);
    }

    private static boolean isWebp(byte[] bytes) {
        return bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private static boolean isJpeg(byte[] bytes) {
        return bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;
    }

    private static boolean isPng(byte[] bytes) {
        return bytes.length >= PNG_MAGIC.length
                && Arrays.equals(bytes, 0, PNG_MAGIC.length, PNG_MAGIC, 0, PNG_MAGIC.length);
    }
}
