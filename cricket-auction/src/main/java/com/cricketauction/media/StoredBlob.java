package com.cricketauction.media;

import java.util.Arrays;

/**
 * Stored object payload and content type returned by {@link BlobStorage#get(String)}.
 */
public record StoredBlob(String contentType, byte[] bytes) {

    public StoredBlob {
        bytes = bytes == null ? new byte[0] : Arrays.copyOf(bytes, bytes.length);
    }

    @Override
    public byte[] bytes() {
        return Arrays.copyOf(bytes, bytes.length);
    }
}
