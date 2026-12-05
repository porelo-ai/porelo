package org.fuin.porelo.organization.gittree;

/**
 * A class outside the Git adapter's module that names the adapter's state, as none may: what the
 * organization boundary's rule is shown to find. It sits in the adapter's package, the one place
 * from which the package-private state can be named at all.
 */
public final class PlantedTreeReader {

    private PlantedTreeReader() {}

    /**
     * Reads the adapter's state past its API.
     *
     * @param files The adapter's files.
     * @return The same files.
     */
    static Object read(final TreeFiles files) {
        return files;
    }
}
