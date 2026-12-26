package org.fuin.porelo.wire.adapter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.ProgramWriters;
import org.jspecify.annotations.Nullable;

/**
 * Where adapters are found: one directory per adapter, {@code adapters/<name>/adapter}, under the
 * account's data directory or the packaged {@code /usr/libexec/porelo}, whatever services the
 * adapter offers. On macOS and Windows nothing is packaged there, and the second place is the
 * directory {@code adapters} beside the running program; the file is {@code adapter.exe} on
 * Windows.
 *
 * <p>Porelo runs only the file {@value #EXECUTABLE} of a directory and reads nothing else there: a
 * directory may hold a tree or a bill of materials beside it. The account's adapter shadows a
 * packaged one of the same name, even when the account's is refused. Each adapter is asked what it
 * describes, and the answer is kept by the executable's path, size and change time, so an unchanged
 * adapter is asked once. An adapter whose describe cannot be read, or names another adapter than
 * its directory does, is listed with its refusal.
 *
 * <p><strong>What a file must be.</strong> The file {@value #EXECUTABLE} must be a regular file its
 * owner may execute, and nobody else may be able to rewrite it, as {@link ProgramWriters} says for
 * each system. A symbolic link is followed only while its target stays under the root it lies in.
 * An {@value #EXECUTABLE} that is none of this is listed refused, and still hides a packaged
 * adapter of the same name, so that a broken copy of the account's is never replaced silently by
 * another. A directory without an {@value #EXECUTABLE} is not an adapter.
 */
public final class AdapterDirectory {

    /** The directory under a data directory or the packaged location. */
    public static final String DIRECTORY = "adapters";

    /** The file of an adapter's directory Porelo runs. */
    public static final String EXECUTABLE = "adapter";

    /** Where packages install adapters. */
    public static final Path PACKAGED = Path.of("/usr/libexec/porelo/adapters");

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,62}");

    private static final Map<Key, Outcome> CACHE = new ConcurrentHashMap<>();

    private final List<Path> roots;

    private final HostSystem system;

    private final Writers writers;

    /** Says why a file may not be started since others could change it, or {@code null}. */
    @FunctionalInterface
    interface Writers {
        @Nullable String refusal(Path executable);
    }

    /**
     * An adapter found, or refused.
     *
     * @param name The directory's name, which is the adapter's.
     * @param executable The file that is run.
     * @param description What it described; {@code null} when it was refused as a whole.
     * @param refusal Why it is refused, naming it; {@code null} when it is usable.
     */
    public record Found(
            String name,
            Path executable,
            @Nullable AdapterDescription description,
            @Nullable String refusal) {

        /**
         * Tells whether it can be used.
         *
         * @return Whether it is not refused.
         */
        public boolean usable() {
            return refusal == null;
        }
    }

    private record Key(Path path, long size, long changed) {}

    /** What a root holds under one name: the file, and why its shape refuses it, if it does. */
    private record Candidate(Path executable, @Nullable String refusal) {}

    private record Outcome(@Nullable AdapterDescription description, @Nullable String refusal) {}

    /**
     * Looks in the given directories.
     *
     * @param roots The {@code adapters} directories, the account's own first; they need not exist.
     */
    public AdapterDirectory(final List<Path> roots) {
        this(roots, HostSystem.current(), ProgramWriters::refusal);
    }

    /** Takes the system and its rule, for a test. */
    AdapterDirectory(final List<Path> roots, final HostSystem system, final Writers writers) {
        this.roots = List.copyOf(roots);
        this.system = system;
        this.writers = writers;
    }

    /**
     * Returns the directories for one account: its own, then the packaged one.
     *
     * @param dataHome The account's Porelo data directory.
     * @return The finder.
     */
    public static AdapterDirectory standard(final Path dataHome) {
        return new AdapterDirectory(List.of(own(dataHome), packaged()));
    }

    /**
     * Returns where the account's own adapters lie.
     *
     * @param dataHome The account's Porelo data directory.
     * @return The directory in it; on Windows the one below {@code LOCALAPPDATA}, whatever is
     *     given.
     */
    public static Path own(final Path dataHome) {
        final Path data = HostSystem.current() == HostSystem.WINDOWS ? accountDataHome() : dataHome;
        return data.resolve(DIRECTORY);
    }

    /**
     * Returns where adapters are installed for every account: {@link #PACKAGED}, and on macOS and
     * Windows the directory beside the running program, found by the program's own path.
     *
     * @return The directory, which need not exist.
     */
    public static Path packaged() {
        return packaged(HostSystem.current(), () -> ProcessHandle.current().info().command());
    }

    /** Takes the system and the running program, for a test. */
    static Path packaged(final HostSystem system, final Supplier<Optional<String>> running) {
        if (system == HostSystem.LINUX) {
            return PACKAGED;
        }
        final String program =
                running.get()
                        .orElseThrow(
                                () ->
                                        new IllegalStateException(
                                                "The system does not say where this program lies"));
        try {
            return Path.of(program).toRealPath().resolveSibling(DIRECTORY);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("Cannot find this program at " + program, ex);
        }
    }

    /**
     * Returns the running account's catalog: its own adapters under the Porelo data directory
     * ({@code $XDG_DATA_HOME/porelo}, else {@code ~/.local/share/porelo}; on Windows {@code porelo}
     * below {@code LOCALAPPDATA}), then the packaged ones.
     *
     * @return The finder.
     */
    public static AdapterDirectory account() {
        return standard(accountDataHome());
    }

    private static Path accountDataHome() {
        return dataHome(
                HostSystem.current(), System::getenv, Path.of(System.getProperty("user.home")));
    }

    /** Takes the system, its environment and the account's home, for a test. */
    static Path dataHome(
            final HostSystem system,
            final Function<String, @Nullable String> environment,
            final Path home) {
        final boolean windows = system == HostSystem.WINDOWS;
        final String data = environment.apply(windows ? "LOCALAPPDATA" : "XDG_DATA_HOME");
        final Path base =
                data != null && !data.isBlank() && Path.of(data).isAbsolute()
                        ? Path.of(data)
                        : windows
                                ? home.resolve("AppData").resolve("Local")
                                : home.resolve(".local").resolve("share");
        return base.resolve("porelo");
    }

    /**
     * Returns the directories looked in.
     *
     * @return Them, the account's own first.
     */
    public List<Path> roots() {
        return roots;
    }

    /**
     * Returns the executable of an adapter, without asking it anything.
     *
     * @param name The adapter's name.
     * @return The account's, else the packaged one; empty when none is installed.
     */
    public Optional<Path> executable(final String name) {
        final Candidate winner = winners().get(name);
        return winner == null || winner.refusal() != null
                ? Optional.empty()
                : Optional.of(winner.executable());
    }

    /**
     * Returns every adapter, one per name, the account's own taking the name from a packaged one.
     *
     * @param wait How long one may take to describe itself.
     * @return The adapters sorted by name, refused ones with their refusal.
     * @throws java.io.UncheckedIOException When a directory that exists cannot be listed.
     */
    public List<Found> all(final Duration wait) {
        final List<Found> found = new ArrayList<>();
        for (final Map.Entry<String, Candidate> each : winners().entrySet()) {
            found.add(ask(each.getKey(), each.getValue(), wait));
        }
        return found;
    }

    /**
     * Returns one adapter, asking only it.
     *
     * @param name The adapter's name.
     * @param wait How long it may take to describe itself.
     * @return The adapter, refused with its refusal when it cannot be used; empty when none of that
     *     name is installed.
     */
    public List<Found> one(final String name, final Duration wait) {
        final Candidate winner = winners().get(name);
        return winner == null ? List.of() : List.of(ask(name, winner, wait));
    }

    /**
     * Returns the adapters that serve a service.
     *
     * <p>An adapter whose describe cannot be used at all is among them, refused, since it may serve
     * anything. One that describes itself but leaves the service out is not. One that names the
     * service wrongly - a contract or version Porelo does not speak, an unknown or missing function
     * - is refused for it, and its other services are not held against it.
     *
     * @param service The service's name, as a describe gives it.
     * @param known The contracts of that kind of service.
     * @param wait How long one may take to describe itself.
     * @return The adapters sorted by name.
     */
    public List<Found> serving(
            final String service, final List<Contract> known, final Duration wait) {
        return serving(all(wait), service, known);
    }

    /**
     * Picks the adapters that serve a service out of what {@link #all(Duration)} found, as {@link
     * #serving(String, List, Duration)} does, so that several services are asked of one describe.
     *
     * @param all The adapters.
     * @param service The service's name, as a describe gives it.
     * @param known The contracts of that kind of service.
     * @return The adapters sorted by name.
     */
    public static List<Found> serving(
            final List<Found> all, final String service, final List<Contract> known) {
        final List<Found> found = new ArrayList<>();
        for (final Found each : all) {
            if (each.description() == null) {
                found.add(each);
                continue;
            }
            try {
                each.description().checkedFor(service, known);
                if (each.description().service(service).isPresent()) {
                    found.add(each);
                }
            } catch (AdapterRefused ex) {
                found.add(
                        new Found(
                                each.name(),
                                each.executable(),
                                each.description(),
                                AdapterWords.shown(
                                        String.valueOf(ex.getMessage())
                                                + " ("
                                                + each.executable()
                                                + ")")));
            }
        }
        return found;
    }

    /**
     * Returns each adapter that is never used, because the account's own of the same name hides it,
     * with the one that is.
     *
     * @return Hidden executable to the executable in use, in the order found.
     */
    public Map<Path, Path> shadowed() {
        final Map<String, Path> first = new LinkedHashMap<>();
        final Map<Path, Path> hidden = new LinkedHashMap<>();
        for (final Path root : roots) {
            for (final Map.Entry<String, Candidate> each : in(root).entrySet()) {
                final String name = each.getKey();
                final Path executable = each.getValue().executable();
                final Path winner = first.putIfAbsent(name, executable);
                if (winner != null) {
                    hidden.put(executable, winner);
                }
            }
        }
        return java.util.Collections.unmodifiableMap(hidden);
    }

    private Map<String, Candidate> winners() {
        final Map<String, Candidate> winners = new java.util.TreeMap<>();
        for (final Path root : roots) {
            in(root).forEach(winners::putIfAbsent);
        }
        return winners;
    }

    /**
     * The adapters of one root: the file {@value #EXECUTABLE} of each directory by name, each with
     * the refusal its shape earns.
     */
    private Map<String, Candidate> in(final Path root) {
        final Map<String, Candidate> found = new java.util.TreeMap<>();
        if (Files.notExists(root)) {
            return found;
        }
        try (Stream<Path> entries = Files.list(root)) {
            for (final Path directory : (Iterable<Path>) entries::iterator) {
                final String name = String.valueOf(directory.getFileName());
                final Path executable = directory.resolve(file());
                if (!NAME.matcher(name).matches()) {
                    continue;
                }
                try {
                    if (holds(directory, executable)) {
                        found.put(
                                name,
                                new Candidate(executable, shape(root, directory, executable)));
                    }
                } catch (IOException ex) {
                    // Not taken for missing, or a packaged one would stand in for it.
                    found.put(
                            name,
                            new Candidate(
                                    executable,
                                    AdapterWords.shown(executable + " cannot be read: " + ex)));
                }
            }
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("Cannot list " + root, ex);
        }
        return found;
    }

    /** Tells whether a directory holds an adapter's file; what cannot be looked at is thrown. */
    private static boolean holds(final Path directory, final Path executable) throws IOException {
        try {
            if (!Files.readAttributes(directory, BasicFileAttributes.class).isDirectory()) {
                return false;
            }
            Files.readAttributes(executable, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException ex) {
            return false;
        }
    }

    private String file() {
        return system == HostSystem.WINDOWS ? EXECUTABLE + ".exe" : EXECUTABLE;
    }

    /** Why a file may not be run, or {@code null} when it may. */
    private @Nullable String shape(final Path root, final Path directory, final Path executable) {
        try {
            final Path inside = root.toRealPath();
            if (!directory.toRealPath().startsWith(inside)
                    || !executable.toRealPath().startsWith(inside)) {
                return AdapterWords.shown(executable + " is a link that leaves " + root);
            }
        } catch (IOException ex) {
            return AdapterWords.shown(executable + " cannot be resolved: " + ex.getMessage());
        }
        if (!Files.isRegularFile(executable)) {
            return AdapterWords.shown(executable + " is not a regular file");
        }
        if (!Files.isExecutable(executable)) {
            return AdapterWords.shown(executable + " is not executable");
        }
        final String others = writers.refusal(executable);
        return others == null ? null : AdapterWords.shown(others);
    }

    private static Found ask(final String name, final Candidate candidate, final Duration wait) {
        final Path executable = candidate.executable();
        if (candidate.refusal() != null) {
            return new Found(name, executable, null, candidate.refusal());
        }
        final Key key;
        try {
            key =
                    new Key(
                            executable,
                            Files.size(executable),
                            Files.getLastModifiedTime(executable)
                                    .to(java.util.concurrent.TimeUnit.NANOSECONDS));
        } catch (IOException ex) {
            return new Found(name, executable, null, executable + " cannot be read");
        }
        final Outcome known = CACHE.get(key);
        if (known != null) {
            return found(name, executable, known);
        }
        final Outcome outcome;
        try {
            final AdapterDescription description = Describe.run(executable, wait);
            if (!name.equals(description.adapter())) {
                outcome =
                        new Outcome(
                                null,
                                AdapterWords.shown(
                                        executable
                                                + " is the adapter '"
                                                + description.adapter()
                                                + "', and its directory is named '"
                                                + name
                                                + "'"));
            } else {
                outcome = new Outcome(description, null);
            }
        } catch (AdapterRefused ex) {
            final Outcome refused =
                    new Outcome(
                            null,
                            AdapterWords.shown(
                                    String.valueOf(ex.getMessage()) + " (" + executable + ")"));
            CACHE.put(key, refused);
            return found(name, executable, refused);
        } catch (Describe.Failed ex) {
            // Not kept: a timeout or a start that failed may pass.
            return new Found(
                    name, executable, null, AdapterWords.shown(String.valueOf(ex.getMessage())));
        }
        CACHE.put(key, outcome);
        return found(name, executable, outcome);
    }

    private static Found found(final String name, final Path executable, final Outcome outcome) {
        return new Found(name, executable, outcome.description(), outcome.refusal());
    }
}
