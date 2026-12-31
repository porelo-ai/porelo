package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.VaultPaths;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused.Reason;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.hardening.AccessChange;
import org.fuin.porelo.core.hardening.AccessList;
import org.fuin.porelo.core.hardening.ClosedDirectories;
import org.fuin.porelo.core.hardening.ClosedDirectories.Identity;
import org.fuin.porelo.core.hardening.DirectoryAccess;
import org.fuin.porelo.core.hardening.DirectoryAccess.Kind;
import org.fuin.porelo.core.hardening.LinuxReadDescriptor;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.SocketPeer;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The directories of this host that persons had mounted into tasks, and what Porelo changed in
 * their access lists for it.
 *
 * <p>Two kinds of files are kept, both written before what they tell of is done: one per use, named
 * by the container that uses the directory, and one per directory with what was changed in it. All
 * of it is read and changed under one lock across processes, so no use is taken while another one
 * decides that it was the last. A use ends with its container, however that went: every start and
 * every removal first settles the uses nobody has any more.
 */
public final class HostDirectories {

    /** Where the directory stands in the task. */
    public static final String MOUNT = "/porelo/exchange";

    /** How long a task may take to say what it has mounted, before the machine's limit factor. */
    private static final Duration EXCHANGE_LIMIT = Duration.ofSeconds(30);

    private static final String USES = "uses";

    private static final String CHANGES = "changes";

    /** Starts the name of a use whose container is not made yet. */
    private static final String UNFINISHED = "start-";

    private static final String SUFFIX = ".json";

    /** Where the process of each use whose container is not made yet is named. */
    private static final String STARTING = "starting";

    private static final String PROCESS = ".pid";

    /** The uses this process is taking: its own number does not say whether it still does. */
    private static final Set<String> OWN = ConcurrentHashMap.newKeySet();

    /** Says what no task may see, asked at each check since it can move. */
    @FunctionalInterface
    interface Closed {

        /**
         * Returns it.
         *
         * @return The closed directories.
         * @throws IOException When it cannot be told.
         */
        ClosedDirectories now() throws IOException;
    }

    private final Path folder;

    private final Closed closed;

    private final DirectoryAccess access;

    private final long person;

    private final Predicate<String> gone;

    /**
     * Constructor.
     *
     * @param folder Where the records are kept.
     * @param closed What no task may see.
     * @param access Reads and changes access lists.
     * @param person The person's number on this host.
     * @param gone Tells of a container's id whether the runtime confirms that it is no more.
     */
    HostDirectories(
            final Path folder,
            final Closed closed,
            final DirectoryAccess access,
            final long person,
            final Predicate<String> gone) {
        this.folder = folder;
        this.closed = closed;
        this.access = access;
        this.person = person;
        this.gone = gone;
    }

    /**
     * Returns the machine's own.
     *
     * @param context The machine.
     * @return Them.
     */
    public static HostDirectories of(final PoreloContext context) {
        return new HostDirectories(
                context.paths().tasks().hostDirectories(),
                () -> closedOn(context),
                DirectoryAccess.ofSystem(),
                SocketPeer.ownUid(),
                id -> context.containers().stateOf(id) == ContainerState.ABSENT);
    }

    /**
     * What is closed on this machine: Porelo's own folders wherever they lie, its vault, the
     * runtime's storage and the person's keys.
     */
    private static ClosedDirectories closedOn(final PoreloContext context) throws IOException {
        final XdgPaths xdg = context.paths().xdg();
        final List<Path> roots =
                new ArrayList<>(
                        List.of(
                                xdg.config(),
                                xdg.data(),
                                xdg.state(),
                                xdg.runtime(),
                                xdg.home().resolve(".ssh"),
                                new VaultPaths(context.paths()).vaultFile(),
                                xdg.data().resolveSibling("containers"),
                                xdg.config().resolveSibling("containers"),
                                xdg.runtime().resolveSibling("containers")));
        final Optional<RuntimeHost> host = context.host();
        if (host.isPresent()) {
            final Path layers =
                    host.get()
                            .layers()
                            .orElseThrow(
                                    () ->
                                            new ClosedDirectories.Unread(
                                                    "the container runtime does not say where its"
                                                            + " storage is"));
            final Path storage = layers.getParent();
            roots.add(storage == null ? layers : storage);
            roots.add(
                    host.get()
                            .running()
                            .orElseThrow(
                                    () ->
                                            new ClosedDirectories.Unread(
                                                    "the container runtime does not say where it"
                                                            + " keeps its running containers")));
        }
        return new ClosedDirectories(List.copyOf(roots), ClosedDirectories.MOUNTS);
    }

    /** A directory of the host is not mounted into a task, which does not start without it. */
    public static final class HostDirectoryRefused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** Why; each name is the contract's word. */
        public enum Reason {
            /** The person did not accept the reminder. */
            NOT_ACCEPTED("the start does not say that the reminder was accepted"),
            /** Nothing stands at the path. */
            NOT_THERE("nothing is there"),
            /** What stands there is no directory. */
            NO_FOLDER("it is no directory"),
            /** No task may see it. */
            KEPT_CLOSED(
                    "it is, holds or lies in what no task may see: Porelo's own files, its"
                            + " containers or your keys"),
            /** Its file system keeps no access lists. */
            NO_ACCESS_LISTS(
                    "its file system keeps no access lists, so the task could not work in it"),
            /** It is another directory than the one the task was made with. */
            REPLACED("another directory stands there now");

            private final String said;

            Reason(final String said) {
                this.said = said;
            }
        }

        private final String path;

        private final Reason reason;

        /**
         * Constructor.
         *
         * @param path The directory's path.
         * @param reason Why.
         */
        public HostDirectoryRefused(final String path, final Reason reason) {
            super("the directory " + path + " of this host is not mounted: " + reason.said);
            this.path = path;
            this.reason = reason;
        }

        /**
         * Returns the directory.
         *
         * @return Its path.
         */
        public String path() {
            return path;
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Reason reason() {
            return reason;
        }
    }

    /** What is known of a task's directory. */
    public sealed interface Known {

        /**
         * The task has one.
         *
         * @param path Its path on this host.
         * @param accepted When the person accepted the reminder.
         */
        record Mounted(String path, Instant accepted) implements Known {}

        /** The task has none. */
        record None() implements Known {}

        /** It cannot be told: the record does not read. */
        record Unknown() implements Known {}
    }

    /**
     * Says which directory of this host a container has.
     *
     * @param tasks Where the records are.
     * @param container The container's id, or {@code null} where none is known.
     * @return What is known; a record that does not read is never taken for none.
     */
    public static Known known(final TaskPaths tasks, final @Nullable String container) {
        if (container == null || !container.matches("\\w[\\w.-]*")) {
            return new Known.Unknown();
        }
        try {
            final Use use = read(use(tasks.hostDirectories(), container));
            return use == null ? new Known.None() : new Known.Mounted(use.path(), use.accepted());
        } catch (final IOException ex) {
            return new Known.Unknown();
        }
    }

    /**
     * Where a directory stands and which one it is.
     *
     * @param path Its path on this host, with every link resolved.
     * @param identity Which directory it is.
     */
    public record Standing(Path path, Identity identity) {

        /**
         * Returns it for another process of Porelo.
         *
         * @return Its members.
         */
        public Map<String, Object> asMap() {
            return Map.of(
                    "path",
                    path.toString(),
                    "device",
                    Long.toUnsignedString(identity.device()),
                    "inode",
                    Long.toUnsignedString(identity.inode()));
        }

        /**
         * Reads one.
         *
         * @param map What {@link #asMap} gave.
         * @return It.
         * @throws IOException When it is none.
         */
        public static Standing read(final Map<?, ?> map) throws IOException {
            try {
                return new Standing(
                        Path.of(text(map, "path")),
                        new Identity(
                                Long.parseUnsignedLong(text(map, "device")),
                                Long.parseUnsignedLong(text(map, "inode"))));
            } catch (final NumberFormatException ex) {
                throw new IOException("a directory's number does not read", ex);
            }
        }
    }

    /**
     * Says where the directory of a container stands, to look into it.
     *
     * @param tasks Where the records are.
     * @param container The container's id.
     * @return It, or {@code null} where there is none or it cannot be told.
     */
    public static @Nullable Standing standing(final TaskPaths tasks, final String container) {
        if (!container.matches("\\w[\\w.-]*")) {
            return null;
        }
        try {
            final Use use = read(use(tasks.hostDirectories(), container));
            return use == null ? null : new Standing(Path.of(use.path()), use.identity());
        } catch (final IOException ex) {
            return null;
        }
    }

    /**
     * Opens a directory to be mounted, once it may be. Nothing is changed or kept.
     *
     * @param asked Its absolute path.
     * @return It, held open: what is checked, changed and kept of it from here on is this one.
     * @throws HostDirectoryRefused When it is not to be mounted.
     * @throws IOException When it cannot be opened or read.
     */
    public Pinned open(final String asked) throws IOException {
        final Path path;
        try {
            path = Path.of(asked).toRealPath();
        } catch (final NoSuchFileException ex) {
            throw new HostDirectoryRefused(asked, Reason.NOT_THERE);
        }
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new HostDirectoryRefused(asked, Reason.NO_FOLDER);
        }
        if (unmountable(path.toString())) {
            throw new IOException(
                    "the directory "
                            + asked
                            + " cannot be mounted: its path holds a colon or a control character");
        }
        final LinuxReadDescriptor descriptor = LinuxReadDescriptor.open(path, true);
        boolean opened = false;
        try {
            final Pinned pinned =
                    new Pinned(asked, path, descriptor, Identity.of(descriptor.path()));
            pinned.refuseReplaced();
            pinned.refuseClosed();
            pinned.list(Kind.ACCESS);
            opened = true;
            return pinned;
        } finally {
            if (!opened) {
                descriptor.close();
            }
        }
    }

    /**
     * Tells whether a path cannot be handed to the container runtime, which ends a path at a colon.
     *
     * @param path The path.
     * @return Whether it cannot.
     */
    public static boolean unmountable(final String path) {
        return path.chars().anyMatch(each -> each == ':' || Character.isISOControl(each));
    }

    /**
     * Returns the directory a container was made with, for its next start.
     *
     * @param container The container's id.
     * @return It, or empty for a container that has none.
     * @throws IOException When the record does not read, which is never taken for none.
     */
    public Optional<Held> held(final String container) throws IOException {
        if (!container.matches("\\w[\\w.-]*")) {
            throw new IOException("no container's id: " + container);
        }
        return Optional.ofNullable(read(use(container))).map(Held::new);
    }

    /** Tells the directory a task was given from the one its running container has. */
    public interface Mounted {

        /**
         * Refuses when a running container has another directory mounted than this one.
         *
         * @param device The number of the file system the container sees it on.
         * @param inode Its number there.
         * @throws HostDirectoryRefused When it is another.
         */
        void refuseOther(long device, long inode);

        /**
         * Refuses when what is made in this directory is not seen in the running container, for a
         * runtime that numbers what it mounts itself. A file with a random name is made through the
         * open directory and taken away again. Which directory the container has is settled before,
         * so the file is seen there only when it is this one, or when somebody who could write in
         * the other one anyway put it there.
         *
         * @param look Looks in the container.
         * @throws HostDirectoryRefused When it is another.
         * @throws IOException When it cannot be told.
         */
        void refuseUnseen(Look look) throws IOException;
    }

    /** Looks at the place in the container where the directory is mounted. */
    @FunctionalInterface
    public interface Look {

        /**
         * Tells whether a name is there.
         *
         * @param name The name.
         * @return Whether it is.
         * @throws IOException When it cannot be told.
         */
        boolean there(String name) throws IOException;
    }

    /**
     * Refuses when a running container has another directory mounted than the one given, before
     * anything of its agent's user runs in it.
     *
     * @param files Knows whether the container's runtime numbers what it mounts itself.
     * @param commands Asks inside the container.
     * @param container The container.
     * @param directory The directory it was given.
     * @param limits The machine's limit factors.
     * @throws HostDirectoryRefused When it has another one.
     * @throws IOException When it cannot be told, which is never taken for the same.
     */
    public static void refuseOther(
            final TaskFiles files,
            final TaskCommands commands,
            final String container,
            final Mounted directory,
            final LimitFactors limits)
            throws IOException {
        final boolean numbered;
        try {
            // Only gVisor keeps the files of a running container from the host's podman, and only
            // it gives a mounted directory a device number of its own.
            numbered = files.archivesWhileRunning(container);
        } catch (final ContainerException ex) {
            throw new IOException(UNREAD, ex);
        }
        if (!numbered) {
            directory.refuseUnseen(
                    name -> {
                        final int exit =
                                commands.askAsRoot(
                                                container,
                                                List.of("test", "-e", MOUNT + "/" + name),
                                                limits.machines(EXCHANGE_LIMIT))
                                        .exitCode();
                        if (exit != 0 && exit != 1) {
                            throw new IOException(UNREAD);
                        }
                        return exit == 0;
                    });
            return;
        }
        final CommandResult seen =
                commands.askAsRoot(
                        container,
                        List.of("stat", "-c", "%d %i", MOUNT),
                        limits.machines(EXCHANGE_LIMIT));
        final String[] said = seen.trimmedOutput().split(" ");
        try {
            if (seen.successful() && said.length == 2) {
                directory.refuseOther(
                        Long.parseUnsignedLong(said[0]), Long.parseUnsignedLong(said[1]));
                return;
            }
        } catch (final NumberFormatException ex) {
            // Said below: what cannot be compared is not taken for the same.
        }
        throw new IOException(UNREAD);
    }

    private static final String UNREAD =
            "which directory the task has at " + MOUNT + " cannot be read";

    /** The directory a stopped or running container was made with. */
    public final class Held implements Mounted {

        private final Use use;

        private Held(final Use use) {
            this.use = use;
        }

        /**
         * Refuses when the container may not start again with it: it is gone, another one stands at
         * its path, or no task may see it any more. Nothing is changed.
         *
         * @throws HostDirectoryRefused When it may not.
         * @throws IOException When it cannot be told.
         */
        public void refuseChanged() throws IOException {
            opened().close();
        }

        /**
         * Judges it once more, right before the container starts, and gives the task's user again
         * what a crash or somebody else took from it.
         *
         * @throws HostDirectoryRefused When the container may not start with it.
         * @throws IOException When something cannot be kept or changed.
         */
        public void renew() throws IOException {
            settle();
            try (Pinned pinned = opened()) {
                FileLocks.holding(
                        lock(),
                        () -> {
                            pinned.refuseReplaced();
                            pinned.refuseClosed();
                            pinned.grant(changes(use.identity()), use.agent());
                            return use;
                        });
            } catch (final DirectoryAccess.Unsupported ex) {
                throw new HostDirectoryRefused(use.path(), Reason.NO_ACCESS_LISTS);
            }
        }

        @Override
        public void refuseOther(final long device, final long inode) {
            if (!new Identity(device, inode).equals(use.identity())) {
                throw new HostDirectoryRefused(use.path(), Reason.REPLACED);
            }
        }

        @Override
        public void refuseUnseen(final Look look) throws IOException {
            try (Pinned pinned = opened()) {
                pinned.refuseUnseen(look);
            }
        }

        private Pinned opened() throws IOException {
            final Path path = Path.of(use.path());
            try {
                if (!path.toRealPath().equals(path) || !Identity.of(path).equals(use.identity())) {
                    throw new HostDirectoryRefused(use.path(), Reason.REPLACED);
                }
            } catch (final NoSuchFileException ex) {
                throw new HostDirectoryRefused(use.path(), Reason.NOT_THERE);
            }
            final Pinned pinned = open(use.path());
            if (!pinned.identity.equals(use.identity())) {
                pinned.close();
                throw new HostDirectoryRefused(use.path(), Reason.REPLACED);
            }
            return pinned;
        }
    }

    /**
     * Ends every use nobody has any more: of a container that is no more, and of a start whose
     * process ended before its container was on record. What Porelo changed for it is undone on the
     * directory itself, unless another task needs it. A directory that is not where it was is not
     * looked for: its record stays, and it is undone once it is back.
     *
     * @return The paths of the directories that were not where they were.
     * @throws IOException When a record does not read or something cannot be undone; the record
     *     then stays.
     */
    public List<String> settle() throws IOException {
        // Asked before the lock is taken, since the runtime can take its time; a container that is
        // no more and a process that ended stay so.
        return settle(
                use ->
                        use.name().startsWith(UNFINISHED)
                                ? !starting(use.name())
                                : gone.test(use.name()));
    }

    /**
     * Ends every use, once every container of the account is removed and none can start.
     *
     * @return The paths of the directories that were not where they were.
     * @throws IOException When a record does not read or something cannot be undone.
     */
    public List<String> settleAll() throws IOException {
        return settle(use -> true);
    }

    private List<String> settle(final Predicate<Use> ended) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        final Set<String> over =
                uses().stream()
                        .filter(ended)
                        .map(Use::name)
                        .collect(Collectors.toUnmodifiableSet());
        if (over.isEmpty() && strays().isEmpty()) {
            return List.of();
        }
        return FileLocks.holding(
                lock(),
                () -> {
                    // Under the lock no start stands between the two files it writes.
                    for (final Path stray : strays()) {
                        Files.deleteIfExists(stray);
                    }
                    final List<Use> all = uses();
                    final List<String> elsewhere = new ArrayList<>();
                    for (final Use use : all) {
                        if (!over.contains(use.name())) {
                            continue;
                        }
                        final LinuxReadDescriptor directory = standing(use.identity(), all);
                        if (directory == null) {
                            elsewhere.add(use.path());
                            continue;
                        }
                        try (directory) {
                            letGo(use, over, directory);
                        }
                    }
                    return elsewhere;
                });
    }

    /** The process files of starts that ended before or after their use was on record. */
    private List<Path> strays() throws IOException {
        final Path starting = folder.resolve(STARTING);
        final List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(starting)) {
            return found;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(starting, "*" + PROCESS)) {
            for (final Path file : files) {
                final String named = String.valueOf(file.getFileName());
                if (!Files.exists(
                        use(named.substring(0, named.length() - PROCESS.length())),
                        LinkOption.NOFOLLOW_LINKS)) {
                    found.add(file);
                }
            }
        } catch (final java.nio.file.DirectoryIteratorException ex) {
            throw ex.getCause();
        }
        return found;
    }

    /** Whether the process that takes a use still does. */
    private boolean starting(final String name) {
        final long own = ProcessHandle.current().pid();
        return HelperPid.verified(process(name))
                .filter(process -> process.pid() != own || OWN.contains(name))
                .isPresent();
    }

    /** Opens a recorded directory where one of its uses says it is, never what replaced it. */
    private static @Nullable LinuxReadDescriptor standing(
            final Identity identity, final List<Use> uses) throws IOException {
        for (final Use use : uses) {
            if (!use.identity().equals(identity)) {
                continue;
            }
            final LinuxReadDescriptor found;
            try {
                found = LinuxReadDescriptor.open(Path.of(use.path()), true);
            } catch (final IOException ex) {
                // Nothing, or no directory, stands there now.
                continue;
            }
            if (Identity.of(found.path()).equals(identity)) {
                return found;
            }
            found.close();
        }
        return null;
    }

    /** A directory held open from its check until its task runs. */
    public final class Pinned implements AutoCloseable, Mounted {

        private final String asked;

        private final Path path;

        private final LinuxReadDescriptor descriptor;

        private final Identity identity;

        private Pinned(
                final String asked,
                final Path path,
                final LinuxReadDescriptor descriptor,
                final Identity identity) {
            this.asked = asked;
            this.path = path;
            this.descriptor = descriptor;
            this.identity = identity;
        }

        /**
         * Returns where it stands on this host.
         *
         * @return Its path with every link resolved.
         */
        public Path path() {
            return path;
        }

        /**
         * Refuses when another directory, or none, stands at the path now.
         *
         * @throws HostDirectoryRefused When it does.
         * @throws IOException When it cannot be told.
         */
        public void refuseReplaced() throws IOException {
            try {
                if (standing().equals(path)
                        && path.toRealPath().equals(path)
                        && Identity.of(path).equals(identity)) {
                    return;
                }
            } catch (final NoSuchFileException ex) {
                throw new HostDirectoryRefused(asked, Reason.NOT_THERE);
            }
            throw new HostDirectoryRefused(asked, Reason.REPLACED);
        }

        /** Where the open directory itself is now, as the kernel says, whatever its path was. */
        private Path standing() throws IOException {
            return Files.readSymbolicLink(descriptor.path());
        }

        private void refuseClosed() throws IOException {
            final boolean holds;
            try {
                final ClosedDirectories now = closed.now();
                // The open one is judged, since its access lists are what changes: at its path
                // another one can stand for a moment.
                holds = now.holds(standing());
            } catch (final ClosedDirectories.Unread ex) {
                final HostDirectoryRefused refused =
                        new HostDirectoryRefused(asked, Reason.KEPT_CLOSED);
                refused.addSuppressed(ex);
                throw refused;
            }
            if (holds) {
                throw new HostDirectoryRefused(asked, Reason.KEPT_CLOSED);
            }
        }

        @Override
        public void refuseOther(final long device, final long inode) {
            if (!new Identity(device, inode).equals(identity)) {
                throw new HostDirectoryRefused(asked, Reason.REPLACED);
            }
        }

        @Override
        public void refuseUnseen(final Look look) throws IOException {
            final String name = ".porelo-" + UUID.randomUUID();
            final Path made = descriptor.path().resolve(name);
            Files.createFile(
                    made,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
            try {
                if (look.there(name)) {
                    return;
                }
                if (Files.notExists(made, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException(
                            "somebody took away the file "
                                    + name
                                    + " that shows whether the task has the directory "
                                    + asked);
                }
            } finally {
                Files.deleteIfExists(made);
            }
            throw new HostDirectoryRefused(asked, Reason.REPLACED);
        }

        /**
         * Lets a task's user work in the directory: keeps that it will be used, then what will be
         * changed, and only then changes its access lists.
         *
         * @param agent The number of the task's user on this host.
         * @param container The name of the container that is about to be made.
         * @param accepted When the person accepted the reminder.
         * @return The use, to be told what becomes of it.
         * @throws HostDirectoryRefused When it is not to be mounted any more.
         * @throws IOException When something of it cannot be kept or changed; then it is as it was.
         */
        public Taken take(final long agent, final String container, final Instant accepted)
                throws IOException {
            settle();
            return FileLocks.holding(
                    lock(),
                    () -> {
                        refuseReplaced();
                        refuseClosed();
                        final Use use =
                                new Use(
                                        UNFINISHED + UUID.randomUUID(),
                                        path.toString(),
                                        identity,
                                        agent,
                                        container,
                                        accepted);
                        // Read before anything is written: an unread one could be the change of
                        // another task that this one would then keep as the person's own.
                        final Changes before = changes(identity);
                        Directories.create(process(use.name()).getParent());
                        HelperPid.record(process(use.name()));
                        // Before the use can be read: another start of this process settles, too.
                        OWN.add(use.name());
                        boolean taken = false;
                        try {
                            write(use(use.name()), use.asMap());
                            grant(before, agent);
                            taken = true;
                        } catch (final IOException | RuntimeException ex) {
                            try {
                                letGo(use, Set.of(use.name()), descriptor);
                            } catch (final IOException | RuntimeException left) {
                                ex.addSuppressed(left);
                            }
                            if (ex instanceof DirectoryAccess.Unsupported) {
                                throw new HostDirectoryRefused(asked, Reason.NO_ACCESS_LISTS);
                            }
                            throw ex;
                        } finally {
                            if (!taken) {
                                OWN.remove(use.name());
                            }
                        }
                        return new Taken(use, this);
                    });
        }

        private void grant(final @Nullable Changes before, final long agent) throws IOException {
            final AccessList own = list(Kind.ACCESS);
            final AccessList inherited = access.read(descriptor, Kind.INHERITED);
            final AccessChange.Changed used =
                    (before == null ? AccessChange.NOTHING : before.access())
                            .granting(own, List.of(agent));
            final AccessChange.Changed handedOn =
                    (before == null ? AccessChange.NOTHING : before.inherited())
                            .granting(inherited, List.of(person, agent));
            write(
                    changesFile(identity),
                    new Changes(identity, used.change(), handedOn.change()).asMap());
            put(descriptor, Kind.ACCESS, own, used.list());
            put(descriptor, Kind.INHERITED, inherited, handedOn.list());
        }

        /** The list, from the mode where the directory has none of its own. */
        private AccessList list(final Kind kind) throws IOException {
            try {
                return current(descriptor, kind);
            } catch (final DirectoryAccess.Unsupported ex) {
                throw new HostDirectoryRefused(asked, Reason.NO_ACCESS_LISTS);
            }
        }

        @Override
        public void close() throws IOException {
            descriptor.close();
        }
    }

    private AccessList current(final LinuxReadDescriptor directory, final Kind kind)
            throws IOException {
        final AccessList list = access.read(directory, kind);
        return list != null ? list : AccessList.of(Files.getPosixFilePermissions(directory.path()));
    }

    private void put(
            final LinuxReadDescriptor directory,
            final Kind kind,
            final @Nullable AccessList before,
            final @Nullable AccessList after)
            throws IOException {
        if (java.util.Objects.equals(before, after)) {
            return;
        }
        if (after != null) {
            access.write(directory, kind, after);
        } else if (kind == Kind.INHERITED) {
            access.removeInherited(directory);
        }
    }

    /** One start's use of a directory, until its container runs or is gone. */
    public final class Taken {

        private Use use;

        private @Nullable String made;

        private final Pinned pinned;

        private Taken(final Use use, final Pinned pinned) {
            this.use = use;
            this.pinned = pinned;
        }

        /**
         * Returns the container that was made with the directory.
         *
         * @return Its id, or {@code null} while none is.
         */
        public @Nullable String container() {
            return made;
        }

        /**
         * Keeps which container uses the directory, before it first runs.
         *
         * @param id The container's id.
         * @throws IOException When it cannot be kept.
         */
        public void made(final String id) throws IOException {
            // Known before it is kept: a container whose record fails still has to be removed.
            made = id;
            FileLocks.holding(
                    lock(),
                    () -> {
                        final Use named = use.named(id);
                        write(use(id), named.asMap());
                        forget(use);
                        use = named;
                        return id;
                    });
        }

        /**
         * Takes the use back, once no container has the directory: what Porelo changed for it is
         * undone unless another task needs it.
         *
         * @throws IOException When something cannot be undone; the record then stays.
         */
        public void release() throws IOException {
            // First: what fails below is then left to the next start or removal.
            OWN.remove(use.name());
            FileLocks.holding(
                    lock(),
                    () -> {
                        letGo(use, Set.of(use.name()), pinned.descriptor);
                        return use;
                    });
        }
    }

    /**
     * Undoes what no other use needs, then forgets the use; repeated, it ends the same.
     *
     * @param use The use that ends.
     * @param over The names of all uses that end now, which need nothing any more.
     * @param directory The directory itself.
     */
    private void letGo(final Use use, final Set<String> over, final LinuxReadDescriptor directory)
            throws IOException {
        final List<Use> others =
                uses().stream()
                        .filter(each -> !over.contains(each.name()))
                        .filter(each -> each.identity().equals(use.identity()))
                        .toList();
        final Changes changed = changes(use.identity());
        if (changed != null) {
            final AccessList own = current(directory, Kind.ACCESS);
            final AccessList inherited = access.read(directory, Kind.INHERITED);
            final Path file = changesFile(use.identity());
            if (others.isEmpty()) {
                put(directory, Kind.INHERITED, inherited, changed.inherited().undone(inherited));
                put(directory, Kind.ACCESS, own, changed.access().undone(own));
                Files.deleteIfExists(file);
            } else if (others.stream().noneMatch(each -> each.agent() == use.agent())) {
                final AccessChange.Changed used = changed.access().takingBack(own, use.agent());
                final AccessChange.Changed handedOn =
                        changed.inherited().takingBack(inherited, use.agent());
                put(directory, Kind.INHERITED, inherited, handedOn.list());
                put(directory, Kind.ACCESS, own, used.list());
                write(file, new Changes(use.identity(), used.change(), handedOn.change()).asMap());
            }
        }
        forget(use);
    }

    private void forget(final Use use) throws IOException {
        Files.deleteIfExists(use(use.name()));
        Files.deleteIfExists(process(use.name()));
        OWN.remove(use.name());
    }

    private Path process(final String name) {
        return folder.resolve(STARTING).resolve(name + PROCESS);
    }

    private Path lock() {
        return folder.resolve("lock");
    }

    private Path use(final String name) {
        return use(folder, name);
    }

    private static Path use(final Path folder, final String name) {
        return folder.resolve(USES).resolve(name + SUFFIX);
    }

    private Path changesFile(final Identity identity) {
        return folder.resolve(CHANGES)
                .resolve(
                        Long.toUnsignedString(identity.device())
                                + "-"
                                + Long.toUnsignedString(identity.inode())
                                + SUFFIX);
    }

    private List<Use> uses() throws IOException {
        final List<Use> found = new ArrayList<>();
        if (!Files.isDirectory(folder.resolve(USES))) {
            return found;
        }
        try (DirectoryStream<Path> files =
                Files.newDirectoryStream(folder.resolve(USES), "*" + SUFFIX)) {
            for (final Path file : files) {
                final Use use = read(file);
                if (use != null) {
                    found.add(use);
                }
            }
        } catch (final java.nio.file.DirectoryIteratorException ex) {
            throw ex.getCause();
        }
        return found;
    }

    /**
     * One use of a directory by one container.
     *
     * @param name The container's id, or a name of its own until the container is made.
     * @param path The directory's path on this host.
     * @param identity Which directory it is.
     * @param agent The number of the task's user on this host.
     * @param container The container's name.
     * @param accepted When the person accepted the reminder.
     */
    private record Use(
            String name,
            String path,
            Identity identity,
            long agent,
            String container,
            Instant accepted) {

        private Use named(final String id) {
            return new Use(id, path, identity, agent, container, accepted);
        }

        private Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("path", path);
            map.put("device", Long.toUnsignedString(identity.device()));
            map.put("inode", Long.toUnsignedString(identity.inode()));
            map.put("agent", String.valueOf(agent));
            map.put("container", container);
            map.put("accepted", accepted.toString());
            return map;
        }
    }

    /**
     * What Porelo changed in one directory.
     *
     * @param identity Which directory it is.
     * @param access In its own access list.
     * @param inherited In the one it hands on.
     */
    private record Changes(Identity identity, AccessChange access, AccessChange inherited) {

        private Map<String, Object> asMap() {
            return Map.of("access", access.asMap(), "inherited", inherited.asMap());
        }
    }

    private static @Nullable Use read(final Path file) throws IOException {
        final Map<?, ?> map = document(file);
        if (map == null) {
            return null;
        }
        final String named = String.valueOf(file.getFileName());
        try {
            return new Use(
                    named.substring(0, named.length() - SUFFIX.length()),
                    text(map, "path"),
                    new Identity(
                            Long.parseUnsignedLong(text(map, "device")),
                            Long.parseUnsignedLong(text(map, "inode"))),
                    Long.parseLong(text(map, "agent")),
                    text(map, "container"),
                    Instant.parse(text(map, "accepted")));
        } catch (final NumberFormatException | DateTimeParseException ex) {
            throw new IOException(file + " does not read", ex);
        }
    }

    private @Nullable Changes changes(final Identity identity) throws IOException {
        final Map<?, ?> map = document(changesFile(identity));
        return map == null
                ? null
                : new Changes(
                        identity,
                        AccessChange.read(map.get("access")),
                        AccessChange.read(map.get("inherited")));
    }

    private static String text(final Map<?, ?> map, final String member) throws IOException {
        if (map.get(member) instanceof String text) {
            return text;
        }
        throw new IOException("a record of a host directory lacks " + member);
    }

    private static @Nullable Map<?, ?> document(final Path file) throws IOException {
        final String text;
        try {
            text = Files.readString(file);
        } catch (final NoSuchFileException ex) {
            return null;
        }
        try {
            if (Json.parse(text) instanceof Map<?, ?> map) {
                return map;
            }
        } catch (final RuntimeException ex) {
            throw new IOException(file + " does not read", ex);
        }
        throw new IOException(file + " does not read");
    }

    /** Replaces a file as a whole, on the disk before it returns: a change may follow it. */
    private static void write(final Path file, final Map<String, Object> content)
            throws IOException {
        final Path directory = Directories.create(file.getParent());
        final Path fresh =
                Files.createTempFile(
                        directory,
                        ".new-",
                        ".tmp",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(fresh, Json.write(content) + "\n", StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(fresh, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE);
            // The name as well, or a power cut leaves the change without its record.
            try (FileChannel names = FileChannel.open(directory, StandardOpenOption.READ)) {
                names.force(true);
            }
        } finally {
            Files.deleteIfExists(fresh);
        }
    }
}
