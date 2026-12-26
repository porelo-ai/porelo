package org.fuin.porelo.app.base;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * Reads how gVisor is installed on this machine, as {@code porelo-gvisor.sh status} does: nothing
 * is taken for there that is not root's alone, and nothing for absent that cannot be read.
 */
public final class GvisorInstallation {

    /** The release this Porelo installs. {@code porelo-gvisor.sh} names the same one. */
    public static final String RELEASE = "20261224.0";

    /** The oldest release this Porelo still runs a task on. */
    public static final String OLDEST = "20261224.0";

    /** What an administrator installs or raises it with. */
    public static final String INSTALL = "sudo /usr/share/porelo/setup/porelo-gvisor.sh install";

    /** Where its releases lie, with the link {@code current} to the one in use. */
    static final Path DIRECTORY = Path.of("/usr/lib/porelo-gvisor");

    /** What makes its feature lock again after each boot. */
    static final Path LOCKS = Path.of("/etc/tmpfiles.d/porelo-feature-gvisor.conf");

    private static final Pattern NUMBERED = Pattern.compile("(20[0-9]{6})\\.([0-9]{1,6})");

    private static final int DIRECTORY_TYPE = 0040000;

    private static final int FILE_TYPE = 0100000;

    private static final int LINK_TYPE = 0120000;

    /** How it stands. */
    public enum State {

        /** Nothing of it is there. */
        ABSENT,

        /** All of it is there, at an accepted release. */
        INSTALLED,

        /** A part is missing, or its release is older than {@link #OLDEST}. */
        PARTIAL,

        /** It cannot be read, or it is not root's alone. */
        UNREAD
    }

    /**
     * What was found.
     *
     * @param state How it stands.
     * @param release The release in use, or {@code null} when none can be told.
     * @param missing For {@link State#PARTIAL}, what is not there; empty otherwise.
     * @param reason For {@link State#UNREAD}, why; {@code null} otherwise.
     */
    public record Found(
            State state, @Nullable String release, List<String> missing, @Nullable String reason) {

        /** Copies the missing parts. */
        public Found {
            missing = List.copyOf(missing);
        }

        /**
         * Says whether it runs at an accepted release older than the one this Porelo names.
         *
         * @return {@code true} for an older one that still carries a task.
         */
        public boolean older() {
            return state == State.INSTALLED && release != null && compare(release, RELEASE) < 0;
        }
    }

    private final Path directory;

    private final Path configuration;

    private final Path lock;

    private final RootOwnedFile.Attributes attributes;

    /**
     * Creates a reader of an installation that lies elsewhere, as in a test.
     *
     * @param directory Holds the releases and the link to the one in use.
     * @param configuration Makes the feature's lock at each boot.
     * @param lock The feature's lock.
     * @param attributes Reads a file's owner and mode.
     */
    public GvisorInstallation(
            final Path directory,
            final Path configuration,
            final Path lock,
            final RootOwnedFile.Attributes attributes) {
        this.directory = directory;
        this.configuration = configuration;
        this.lock = lock;
        this.attributes = attributes;
    }

    /**
     * Returns the reader of this machine's installation.
     *
     * @return The reader.
     */
    public static GvisorInstallation here() {
        return new GvisorInstallation(
                AccountPaths.packaged(DIRECTORY),
                AccountPaths.packaged(LOCKS),
                FeatureLocks.system().lockFile(Features.GVISOR),
                path -> Files.readAttributes(path, "unix:uid,mode", LinkOption.NOFOLLOW_LINKS));
    }

    /**
     * Reads it.
     *
     * @return What was found.
     */
    public Found read() {
        try {
            final boolean present = there(directory);
            final boolean configured = there(configuration);
            final boolean locked = there(lock);
            final boolean recorded = records();
            if (!present && !configured && !locked && !recorded) {
                return new Found(State.ABSENT, null, List.of(), null);
            }
            final List<String> missing = new ArrayList<>();
            final String release = present ? release(missing) : null;
            if (release == null) {
                missing.add("current release link");
            } else if (compare(release, OLDEST) < 0) {
                missing.add("gVisor " + RELEASE);
            }
            if (!configured) {
                missing.add("feature lock configuration");
            }
            if (!locked) {
                missing.add("feature lock");
            }
            if (!recorded) {
                missing.add("feature records directory");
            }
            return new Found(
                    missing.isEmpty() ? State.INSTALLED : State.PARTIAL, release, missing, null);
        } catch (final IOException | RuntimeException ex) {
            return new Found(State.UNREAD, null, List.of(), why(ex));
        }
    }

    private boolean records() throws IOException {
        final Path records = lock.resolveSibling("gvisor.d");
        final Map<String, Object> values;
        try {
            values = attributes.read(records);
        } catch (final NoSuchFileException ex) {
            return false;
        }
        if (!there(java.util.Objects.requireNonNull(records.getParent()))
                || !Integer.valueOf(0).equals(values.get("uid"))
                || mode(values) != (DIRECTORY_TYPE | 01777)) {
            throw new IOException(records + " is not root's records directory with mode 1777");
        }
        return true;
    }

    private static String why(final Exception ex) {
        final String said = ex.getMessage();
        return ex.getClass().getSimpleName() + (said == null ? "" : ": " + said);
    }

    /** The release {@code current} names, its files checked; {@code null} without the link. */
    private @Nullable String release(final List<String> missing) throws IOException {
        final Path current = directory.resolve("current");
        final Map<String, Object> link;
        try {
            link = attributes.read(current);
        } catch (final NoSuchFileException ex) {
            return null;
        }
        if ((mode(link) & 0170000) != LINK_TYPE || !Integer.valueOf(0).equals(link.get("uid"))) {
            throw new IOException(current + " is not a link of root's");
        }
        final String release = Files.readSymbolicLink(current).toString();
        if (!NUMBERED.matcher(release).matches()) {
            throw new IOException(current + " names no release");
        }
        final Path files = directory.resolve(release);
        if (!there(files)) {
            missing.add("the files of gVisor " + release);
            return release;
        }
        boolean helpers = false;
        try (Stream<Path> tree = Files.walk(files)) {
            for (final Path each : (Iterable<Path>) tree::iterator) {
                final int type = rootsAlone(each) & 0170000;
                helpers |= type == FILE_TYPE && each.startsWith(files.resolve("gvisor-bin"));
            }
        }
        for (final String program : List.of("runsc", "containerd-shim-runsc-v1")) {
            final Path file = files.resolve(program);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isExecutable(file)) {
                missing.add(program);
            }
        }
        if (!helpers) {
            missing.add("gvisor-bin helpers");
        }
        return release;
    }

    /** Whether a path is there; it and every directory above it have to be root's alone. */
    private boolean there(final Path path) throws IOException {
        try {
            attributes.read(path);
        } catch (final NoSuchFileException ex) {
            return false;
        }
        final List<Path> above = new ArrayList<>();
        for (Path each = path; each != null; each = each.getParent()) {
            above.addFirst(each);
        }
        for (final Path each : above) {
            rootsAlone(each);
        }
        return true;
    }

    /** The mode of a file or directory that is root's and that nobody else may write. */
    private int rootsAlone(final Path path) throws IOException {
        final Map<String, Object> values = attributes.read(path);
        final int mode = mode(values);
        final int type = mode & 0170000;
        if (type != DIRECTORY_TYPE && type != FILE_TYPE) {
            throw new IOException(path + " is neither a file nor a directory");
        }
        if (!Integer.valueOf(0).equals(values.get("uid"))) {
            throw new IOException(path + " is not root's");
        }
        if ((mode & 0022) != 0) {
            throw new IOException(path + " may be written by others than root");
        }
        return mode;
    }

    private static int mode(final Map<String, Object> values) throws IOException {
        if (!(values.get("mode") instanceof Integer mode)) {
            throw new IOException("no mode was answered");
        }
        return mode;
    }

    /** Compares two releases by their date, then by their number on that day. */
    static int compare(final String one, final String other) {
        final java.util.regex.Matcher first = NUMBERED.matcher(one);
        final java.util.regex.Matcher second = NUMBERED.matcher(other);
        if (!first.matches() || !second.matches()) {
            throw new IllegalArgumentException("no release of gVisor");
        }
        final int day = first.group(1).compareTo(second.group(1));
        return day != 0
                ? day
                : Integer.compare(
                        Integer.parseInt(first.group(2)), Integer.parseInt(second.group(2)));
    }
}
