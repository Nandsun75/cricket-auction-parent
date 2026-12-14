package com.cricketauction.media;

import java.util.Optional;

/**
 * Object storage port for player photos and team logos (ADR-0008, FEAT-004).
 */
public interface BlobStorage {

    void put(String key, String contentType, byte[] bytes);

    Optional<StoredBlob> get(String key);

    void delete(String key);
}
