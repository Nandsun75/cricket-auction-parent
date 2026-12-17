package com.cricketauction.media.internal;

import com.cricketauction.common.logging.FinalLog;
import com.cricketauction.media.BlobStorage;
import com.cricketauction.media.StoredBlob;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * In-memory {@link BlobStorage} for {@code test} (and optionally {@code local}) runs.
 */
@Component
@ConditionalOnProperty(name = "app.blob.provider", havingValue = "memory")
class InMemoryBlobStorage implements BlobStorage {

    private final Map<String, StoredBlob> store = new ConcurrentHashMap<>();

    @Override
    public void put(String key, String contentType, byte[] bytes) {
        FinalLog.timed("blob", "blob.put", () -> store.put(key, new StoredBlob(contentType, bytes)));
    }

    @Override
    public Optional<StoredBlob> get(String key) {
        return FinalLog.timed("blob", "blob.get", () -> Optional.ofNullable(store.get(key)));
    }

    @Override
    public void delete(String key) {
        FinalLog.timed("blob", "blob.delete", () -> {
            store.remove(key);
            return null;
        });
    }
}
