package com.cricketauction.media;

import java.util.Collection;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transaction-aware {@link BlobStorage} cleanup helpers so replaced/deleted blobs are only removed
 * after commit, and newly uploaded blobs are removed if the enclosing transaction rolls back.
 */
public final class BlobCleanups {

    private static final Logger log = LoggerFactory.getLogger(BlobCleanups.class);

    private BlobCleanups() {
    }

    public static void deleteAfterCommit(BlobStorage blobStorage, Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        List<String> copy = List.copyOf(keys);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    copy.forEach(key -> deleteQuietly(blobStorage, key));
                }
            });
        } else {
            copy.forEach(key -> deleteQuietly(blobStorage, key));
        }
    }

    public static void deleteAfterRollback(BlobStorage blobStorage, String key) {
        if (key == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        deleteQuietly(blobStorage, key);
                    }
                }
            });
        }
    }

    public static void deleteQuietly(BlobStorage blobStorage, String key) {
        try {
            blobStorage.delete(key);
        } catch (RuntimeException e) {
            log.warn("Failed to delete blob {}", key, e);
        }
    }
}
