package org.fuin.porelo.app.kernel;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/** A kernel class that can start adapters through a library; imported, never executed. */
public final class PlantedKernelAdapter {

    private PlantedKernelAdapter() {}

    /**
     * Discovers filters by running the adapters' descriptions.
     *
     * @param roots The adapter directories.
     * @return The adapters that describe a filter service.
     */
    public static List<AdapterDirectory.Found> filters(final List<Path> roots) {
        return new AdapterDirectory(roots).serving("filter", List.of(), Duration.ofSeconds(10));
    }
}
