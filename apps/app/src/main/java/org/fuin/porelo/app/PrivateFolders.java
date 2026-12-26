package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.hardening.DefaultAccessLists;
import org.fuin.porelo.core.hardening.HardeningException;
import org.fuin.porelo.core.hardening.OwnerOnlyFiles;

/** The folders in which Porelo keeps what is this account's alone. */
public final class PrivateFolders {

    private PrivateFolders() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Names them.
     *
     * @param paths The account's directories.
     * @return The configuration, data and state directories and that of the review checkouts; none
     *     need exist.
     */
    public static List<Path> of(final XdgPaths paths) {
        return List.of(paths.config(), paths.data(), paths.state(), GatePaths.reviews(paths));
    }

    /**
     * Makes what this process and its children create in them readable by this account alone: the
     * umask for the whole process, and no default access list on the folders, which would overrule
     * it. Before the first thing that writes or starts a program.
     *
     * @param paths The account's directories.
     * @throws HardeningException If one of the two cannot be had, naming the folder.
     */
    public static void fromNowOn(final XdgPaths paths) {
        OwnerOnlyFiles.fromNowOn();
        try {
            DefaultAccessLists.removeFrom(of(paths));
        } catch (final IOException ex) {
            throw new HardeningException(
                    "what Porelo writes would be readable by others: " + ex.getMessage(), ex);
        }
    }
}
