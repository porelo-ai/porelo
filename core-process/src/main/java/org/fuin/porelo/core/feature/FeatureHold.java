package org.fuin.porelo.core.feature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A shared lock on a feature with its record: the feature is held until {@link #close()}. One
 * process holds a feature once, its reason naming every need it holds for.
 */
public final class FeatureHold implements AutoCloseable {
    private final FeatureLocks locks;
    private final FeatureFlock flock;
    private volatile FeatureRecord record;
    private boolean closed;

    FeatureHold(FeatureLocks locks, FeatureFlock flock, FeatureRecord record) {
        this.locks = locks;
        this.flock = flock;
        this.record = record;
    }

    /** The record this hold wrote. */
    public FeatureRecord record() {
        return record;
    }

    /**
     * Rewrites the reason under the same name, the lock staying held, as when the needs it holds
     * for change.
     *
     * @param why The new reason, as a record takes it.
     * @throws IOException When the record cannot be written; the lock is still held.
     */
    public synchronized void why(String why) throws IOException {
        if (closed) throw new IllegalStateException("The hold has been let go");
        final FeatureRecord changed =
                new FeatureRecord(
                        record.feature(),
                        record.holder(),
                        record.user(),
                        record.pid(),
                        record.start(),
                        record.since(),
                        FeatureRecord.requireWhy(why));
        locks.write(changed);
        record = changed;
    }

    /** Removes the record, then lets the lock go with its descriptor. */
    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        final Path file = locks.recordPath(record);
        try {
            Files.deleteIfExists(file);
        } finally {
            flock.close();
        }
    }
}
