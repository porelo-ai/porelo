package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Calls of Windows that answer one account and one access list, whatever is asked. */
record FixedWindowsCalls(String account, Security read) implements WindowsCalls {

    @Override
    public Security security(final Path file) {
        return read;
    }

    @Override
    public void createClosed(final Path folder) throws IOException {
        Files.createDirectory(folder);
    }

    @Override
    public void hold(final Process process, final long bytes) {
        throw new UnsupportedOperationException("holds nothing");
    }
}
