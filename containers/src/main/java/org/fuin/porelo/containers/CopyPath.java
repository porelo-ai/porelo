package org.fuin.porelo.containers;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.archive.TarEntry;

/**
 * A path in a container or a name in an archive, as its parts. It is never opened on this host.
 *
 * @param parts The parts, none of which is empty, {@code .} or {@code ..}.
 */
record CopyPath(List<String> parts) {

    static final int LONGEST = 4096;

    static final int DEEPEST = 100;

    /** Constructor that keeps its own copy. */
    CopyPath {
        parts = List.copyOf(parts);
    }

    /**
     * Reads the path of a call, which is absolute.
     *
     * @throws Refused When it is not, or leads upwards.
     */
    static CopyPath absolute(final String path) {
        if (!path.startsWith("/")) {
            throw new Refused(400, "the parameter path is no path that begins with /");
        }
        return parsed(path, path);
    }

    /**
     * Reads the name of an entry, in or below the folder it is copied to. A slash before it is
     * taken off, as Docker does.
     */
    static CopyPath entry(final TarEntry entry) {
        return parsed(entry.name(), TarEntry.shown(entry.name()));
    }

    private static CopyPath parsed(final String path, final String shown) {
        final List<String> parts = new ArrayList<>();
        for (final String each : path.split("/")) {
            if ("..".equals(each)) {
                throw new Refused(400, "the path '" + StrictObject.shown(shown) + "' holds ..");
            }
            if (!each.isEmpty() && !".".equals(each)) {
                parts.add(each);
            }
        }
        if (path.length() > LONGEST || parts.size() > DEEPEST) {
            throw new Refused(
                    400,
                    "a path has at most "
                            + LONGEST
                            + " bytes and "
                            + DEEPEST
                            + " folders, unlike '"
                            + StrictObject.shown(shown)
                            + "'");
        }
        return new CopyPath(parts);
    }

    /** Whether it is the folder itself that names are below. */
    boolean root() {
        return parts.isEmpty();
    }

    /** The name an archive has it by. */
    String relative() {
        return String.join("/", parts);
    }

    String absolute() {
        return "/" + relative();
    }

    String parent() {
        return new CopyPath(parts.subList(0, parts.size() - 1)).absolute();
    }

    String last() {
        return parts.getLast();
    }
}
