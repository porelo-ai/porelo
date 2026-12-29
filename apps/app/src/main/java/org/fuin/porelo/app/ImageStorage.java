package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AccessMode;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.core.hardening.DefaultAccessLists;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.jspecify.annotations.Nullable;

/**
 * Reports a default access list on the storage of the container runtime that lets others write.
 * What an image's build makes in a folder with one is open to every user of the image, so a start
 * refuses the image. The list is named and left: the storage serves other programs too.
 *
 * @param host The runtime's part on this machine, or empty where it has none.
 */
record ImageStorage(Optional<RuntimeHost> host) {

    private static final String NAME = "image storage";

    /** Where a layer's own files lie in its folder. */
    private static final String FILES = "diff";

    static ImageStorage of(final PoreloContext context) {
        return new ImageStorage(context.host());
    }

    /**
     * Looks at the folder new layers are made in and at the files' folder of each layer there: a
     * layer unpacked under the list hands it on to what a later build adds. A layer this account
     * cannot enter is left out and counted: podman's mapped copy of an image belongs to another uid
     * by design. A start asks the image itself, so it refuses one made of such a layer too.
     *
     * @return The probe.
     */
    Probe probe() {
        if (host.isEmpty()) {
            return Probe.unknown(
                    NAME, "left out: " + MachineReadiness.NO_HOST, "nothing to do on this machine");
        }
        final Optional<Path> layers = host.get().layers();
        if (layers.isEmpty()) {
            return Probe.unknown(
                    NAME,
                    "podman does not say where it keeps its images",
                    "run 'podman info' as this user and fix what it reports");
        }
        try {
            final Found found = look(layers.get());
            final Path open = found.open();
            if (open == null) {
                return Probe.ok(
                        NAME, "no default access list lets others write in it" + found.leftOut());
            }
            // A layer may be of an image no task is made from, so a start may work all the same.
            return open.equals(layers.get())
                    ? Probe.missing(NAME, detail(open), remedy(layers.get()))
                    : Probe.degraded(NAME, detail(open) + found.leftOut(), remedy(layers.get()));
        } catch (final IOException | DirectoryIteratorException ex) {
            return Probe.unknown(
                    NAME,
                    "cannot be looked through: " + ex.getMessage(),
                    "see that this account can read " + layers.get());
        }
    }

    /**
     * What was found.
     *
     * @param open A folder whose list lets others write, or {@code null} where none was found.
     * @param closed How many layers this account cannot enter.
     */
    private record Found(@Nullable Path open, int closed) {

        String leftOut() {
            return closed == 0
                    ? ""
                    : "; "
                            + closed
                            + (closed == 1 ? " layer" : " layers")
                            + " left out, which this account cannot enter";
        }
    }

    private static Found look(final Path layers) throws IOException {
        if (DefaultAccessLists.letsOthersWrite(layers)) {
            return new Found(layers, 0);
        }
        if (!Files.isDirectory(layers)) {
            return new Found(null, 0);
        }
        Path open = null;
        int closed = 0;
        try (DirectoryStream<Path> each = Files.newDirectoryStream(layers)) {
            for (final Path layer : each) {
                if (!isFolder(layer)) {
                    continue;
                }
                if (!enters(layer)) {
                    closed++;
                    continue;
                }
                final Path files = layer.resolve(FILES);
                if (open == null && DefaultAccessLists.letsOthersWrite(files)) {
                    open = files;
                }
            }
        } catch (final IOException | DirectoryIteratorException ex) {
            // A list found already is worth more than what could not be read after it.
            if (open == null) {
                throw ex;
            }
        }
        return new Found(open, closed);
    }

    /** Whether this account may enter a layer; what else keeps it from looking is thrown. */
    private static boolean enters(final Path layer) throws IOException {
        try {
            layer.getFileSystem().provider().checkAccess(layer, AccessMode.EXECUTE);
            return true;
        } catch (final AccessDeniedException ex) {
            return false;
        } catch (final NoSuchFileException ex) {
            // Removed since the storage was listed: it has no list either.
            return true;
        }
    }

    /**
     * Whether an entry is a folder, as each layer is: podman puts files and a device beside them.
     */
    private static boolean isFolder(final Path entry) throws IOException {
        try {
            return Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                    .isDirectory();
        } catch (final NoSuchFileException ex) {
            // Removed since the storage was listed.
            return false;
        }
    }

    private static String detail(final Path open) {
        return "a default access list on "
                + open
                + " lets others write in what is made there, so a start refuses an image built"
                + " on it: a folder such as /etc/porelo in it is open to the agent";
    }

    private static String remedy(final Path layers) {
        return "with no container running, take the list away with 'podman unshare setfacl -R -k "
                + layers
                + "', then build each project's image anew with 'porelo task prepare -p <project>"
                + " --rebuild EVERYTHING'";
    }
}
