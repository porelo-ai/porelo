package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.feature.FeatureHolder;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Reads what this machine carries of Porelo: the installation's kind and each feature's state, as
 * the installation records them ({@code doc/feature-locks.md} and porelo-host's installation
 * contract), with every holder of an installed feature.
 *
 * <p>Every record is read only when it and every directory above it are root's and nobody else may
 * write them, as the host's other files are read ({@link HostCentral#ATTRIBUTES}). A feature whose
 * record cannot be read or is not understood is {@code unread}, naming why, and never {@code
 * absent}: a reader that guessed absent would let a person take a feature for gone that is not.
 */
public final class MachineInstallation {

    /** The installation's record of its kind, under the host's configuration directory. */
    static final String HOST_FILE = "host.yml";

    /** The directory of the features' records, under the host's configuration directory. */
    static final String FEATURES = "features";

    /** The lock every run of the installation holds for its whole length. */
    static final Path INSTALLATION_LOCK = Path.of("/run/porelo-host/installation.lock");

    /** The package that is the filter's record. */
    static final String FILTER_PACKAGE = "porelo-message-sluice-filter";

    /** The installation's root entry, which porelo-host-collection installs. */
    static final Path ROOT_ENTRY = Path.of("/usr/libexec/porelo-host/installation");

    /** The package that installs the root entry. */
    static final String COLLECTION_PACKAGE = "porelo-host-collection";

    /** The system's description of itself, which says which package database it keeps. */
    static final Path OS_RELEASE = Path.of("/etc/os-release");

    /** The features in the installation's order; every one but the filter has a record file. */
    public static final List<String> FEATURE_ORDER =
            List.of("matrix", "forge", "kvm", "vm-pool", "filter");

    private static final String FILTER = "filter";

    private static final int MOST_BYTES = 64 * 1024;

    private static final Set<String> KINDS = Set.of("local", "host");

    private static final Set<String> RECORD_STATES = Set.of("installing", "installed", "removing");

    private static final List<String> RECORD_KEYS = List.of("feature", "state");

    /**
     * What a feature's lock holders are read from.
     *
     * <p>A seam for tests; this machine's is {@link FeatureLocks#holders(String)}.
     */
    @FunctionalInterface
    interface Holders {
        /**
         * Every holder of a feature.
         *
         * @param feature The feature.
         * @return Its holders, or empty when it has no lock file.
         * @throws IOException When they cannot be read.
         */
        Optional<List<FeatureHolder>> of(String feature) throws IOException;
    }

    /**
     * Whether a file's {@code flock} is held, never taking it.
     *
     * <p>A seam for tests; this machine's is {@link FeatureLocks#flockHeld(Path)}.
     */
    @FunctionalInterface
    interface LockReader {
        /**
         * Whether the file's lock is held.
         *
         * @param file The file.
         * @return Whether it is.
         * @throws IOException When that cannot be said.
         */
        boolean held(Path file) throws IOException;
    }

    /**
     * One feature as the installation records it.
     *
     * @param name The feature.
     * @param state {@code installed}, {@code absent}, {@code installing}, {@code removing}, {@code
     *     partial} or {@code unread}.
     * @param stopped For {@code partial} from a record, the state the stopped run left: {@code
     *     installing} or {@code removing}; otherwise {@code null}.
     * @param reason For {@code unread}, why, naming what could not be read; otherwise {@code null}.
     * @param holders Every holder of an installed feature; empty for every other state.
     */
    public record Feature(
            String name,
            String state,
            @Nullable String stopped,
            @Nullable String reason,
            List<FeatureHolder> holders) {

        /** Copies the holders. */
        public Feature {
            holders = List.copyOf(holders);
        }

        /**
         * The feature as the daemon's {@code Installation} answers it.
         *
         * @return Its name, state, {@code stopped} and {@code reason} where set, and its holders.
         */
        public Map<String, Object> json() {
            final Map<String, Object> json = new LinkedHashMap<>();
            json.put("name", name);
            json.put("state", state);
            if (stopped != null) {
                json.put("stopped", stopped);
            }
            if (reason != null) {
                json.put("reason", reason);
            }
            json.put("holders", holders.stream().map(FeatureHolder::json).toList());
            return json;
        }
    }

    /**
     * The installation's kind and its features.
     *
     * @param kind {@code minimal}, {@code local} or {@code host}.
     * @param features The five features, in {@link #FEATURE_ORDER}.
     * @param step Under {@code minimal} only: one sentence naming the step to the full
     *     installation.
     * @param command Under {@code minimal} only: the console command for that step.
     */
    public record Answer(
            String kind, List<Feature> features, @Nullable String step, @Nullable String command) {

        /** Copies the features. */
        public Answer {
            features = List.copyOf(features);
        }

        /**
         * An answer that names no step.
         *
         * @param kind The kind.
         * @param features The features.
         */
        public Answer(final String kind, final List<Feature> features) {
            this(kind, features, null, null);
        }

        /**
         * The answer as the daemon's {@code Installation} gives it.
         *
         * @return Its kind and features.
         */
        public Map<String, Object> json() {
            final Map<String, Object> json = new LinkedHashMap<>();
            json.put("kind", kind);
            json.put("features", features.stream().map(Feature::json).toList());
            if (step != null) json.put("step", step);
            if (command != null) json.put("command", command);
            return json;
        }
    }

    /** The installation's kind cannot be read: nothing is answered, never {@code minimal}. */
    public static final class Unread extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param reason Why, naming the file.
         */
        Unread(final String reason) {
            super(reason);
        }

        @Override
        public String getMessage() {
            return java.util.Objects.requireNonNull(super.getMessage(), "Every refusal says why");
        }
    }

    private final Path hostDirectory;
    private final RootOwnedFile.Attributes attributes;
    private final CommandRunner runner;
    private final Duration limit;
    private final Path osRelease;
    private final Holders holders;
    private final LockReader locks;
    private final Path installationLock;

    /** The installation's root entry, C2's; a test names another. */
    Path rootEntry = ROOT_ENTRY;

    /** The account the step is for: the one this process runs as; a test names another. */
    String login = System.getProperty("user.name");

    /**
     * Reads this machine's installation, each record and its directories checked to be root's.
     *
     * @param context The machine.
     * @return The reader.
     */
    public static MachineInstallation of(final PoreloContext context) {
        final FeatureLocks system = FeatureLocks.system();
        return new MachineInstallation(
                context.paths().hostDirectory(),
                HostCentral.ATTRIBUTES,
                context.runner(),
                context.limits().machines(Duration.ofSeconds(10)),
                OS_RELEASE,
                system::holders,
                system::flockHeld,
                INSTALLATION_LOCK);
    }

    MachineInstallation(
            final Path hostDirectory,
            final RootOwnedFile.Attributes attributes,
            final CommandRunner runner,
            final Duration limit,
            final Path osRelease,
            final Holders holders,
            final LockReader locks,
            final Path installationLock) {
        this.hostDirectory = hostDirectory;
        this.attributes = attributes;
        this.runner = runner;
        this.limit = limit;
        this.osRelease = osRelease;
        this.holders = holders;
        this.locks = locks;
        this.installationLock = installationLock;
    }

    /**
     * Reads the installation's kind and every feature's state.
     *
     * @return The answer.
     * @throws Unread When {@code host.yml} is there and cannot be read or trusted, or names no kind
     *     the installation writes.
     */
    public Answer read() {
        final String kind = kind();
        // The installation lock is read before and after the records: a change that starts or ends
        // between them is read once more, so no record is judged by a lock read at another moment.
        List<Feature> features = List.of();
        for (int attempt = 0; attempt < 2; attempt++) {
            final Running before = running();
            features = features(before);
            if (before.equals(running())) break;
        }
        if (!"minimal".equals(kind)) return new Answer(kind, features);
        final String command = "sudo " + rootEntry + " full --person " + login;
        final String step =
                java.nio.file.Files.isExecutable(rootEntry)
                        ? "The full installation is one step: run its entry as root for "
                                + login
                                + "."
                        : "The full installation needs the package "
                                + COLLECTION_PACKAGE
                                + " first, then one step: run its entry as root for "
                                + login
                                + ".";
        return new Answer(kind, features, step, command);
    }

    private List<Feature> features(final Running running) {
        final List<Feature> features = new ArrayList<>();
        for (final String name : FEATURE_ORDER) {
            final Feature found = FILTER.equals(name) ? filter() : recorded(name, running);
            features.add(found.state().equals("installed") ? withHolders(found) : found);
        }
        return features;
    }

    /** Whether a change of the installation runs, or why that cannot be said. */
    private record Running(boolean held, @Nullable String unsaid) {}

    private Running running() {
        try {
            return new Running(locks.held(installationLock), null);
        } catch (IOException | RuntimeException ex) {
            return new Running(
                    false, "whether " + installationLock + " is held cannot be said: " + why(ex));
        }
    }

    private String kind() {
        return kind(hostDirectory, attributes);
    }

    /**
     * Says whether this machine is a host whose persons start tasks, from its installation's record
     * alone: {@code installation: host} in {@code host.yml}, read as {@link #read()} reads the
     * kind. Neither the host's program nor its configuration directory makes a host: a local
     * installation carries both.
     *
     * <p>A directory without {@code host.yml} is the minimal installation and so no host: the host
     * installation leaves the directory standing without its record after its {@code down}, after
     * {@code minimal} on a local installation and during {@code up} before the record is written.
     *
     * @param hostDirectory The host's configuration directory, {@code /etc/porelo-host} on a real
     *     machine.
     * @param attributes Where each path's owner and mode are read from; {@link
     *     HostCentral#ATTRIBUTES} on a real machine.
     * @return {@code true} for a host; {@code false} where the directory is not there, holds no
     *     {@code host.yml}, or the record says {@code local}.
     * @throws Unread When the directory's attributes cannot be read, or {@code host.yml} is there
     *     and is not root's alone, not YAML, or names no kind the installation writes.
     */
    public static boolean host(
            final Path hostDirectory, final RootOwnedFile.Attributes attributes) {
        try {
            attributes.read(hostDirectory);
        } catch (NoSuchFileException ex) {
            return false;
        } catch (IOException | RuntimeException ex) {
            throw new Unread(hostDirectory + " cannot be read: " + why(ex));
        }
        return "host".equals(kind(hostDirectory, attributes));
    }

    private static String kind(
            final Path hostDirectory, final RootOwnedFile.Attributes attributes) {
        final Path file = hostDirectory.resolve(HOST_FILE);
        final String text;
        try {
            text = rootsText(file, attributes);
        } catch (NoSuchFileException ex) {
            return "minimal";
        } catch (IOException | IllegalArgumentException ex) {
            throw new Unread(file + " cannot be read: " + why(ex));
        }
        final LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        final Object document;
        try {
            document = new Yaml(new SafeConstructor(options)).load(text);
        } catch (YAMLException ex) {
            throw new Unread(file + " is not YAML");
        }
        if (!(document instanceof Map<?, ?> map)) {
            throw new Unread(file + " holds no mapping");
        }
        final Object kind = map.get("installation");
        if (kind == null) {
            throw new Unread(file + " names no installation");
        }
        if (!(kind instanceof String named) || !KINDS.contains(named)) {
            throw new Unread(file + ": installation " + kind + " is neither local nor host");
        }
        return named;
    }

    private Feature recorded(final String name, final Running running) {
        final Path file = hostDirectory.resolve(FEATURES).resolve(name + ".json");
        final String text;
        try {
            text = rootsText(file);
        } catch (NoSuchFileException ex) {
            return state(name, "absent");
        } catch (IOException | IllegalArgumentException ex) {
            return unread(name, file + " cannot be read: " + why(ex));
        }
        final Object document;
        try {
            document = Json.parse(text);
        } catch (JsonException ex) {
            return unread(name, file + " is not JSON");
        }
        if (!(document instanceof Map<?, ?> map)) {
            return unread(name, file + " holds no object");
        }
        for (final Object key : map.keySet()) {
            if (!RECORD_KEYS.contains(key)) {
                return unread(
                        name, file + " holds the key " + key + "; it holds only " + RECORD_KEYS);
            }
        }
        if (!name.equals(map.get("feature"))) {
            return unread(name, file + " names the feature " + map.get("feature"));
        }
        final Object state = map.get("state");
        if (!(state instanceof String recorded) || !RECORD_STATES.contains(recorded)) {
            return unread(name, file + " holds the state " + state);
        }
        if (recorded.equals("installed")) {
            return state(name, "installed");
        }
        final @Nullable String unsaid = running.unsaid();
        if (unsaid != null) return unread(name, unsaid);
        return running.held()
                ? state(name, recorded)
                : new Feature(name, "partial", recorded, null, List.of());
    }

    private Feature filter() {
        final String family;
        try {
            family = packageFamily();
        } catch (IOException ex) {
            return unread(FILTER, osRelease + " cannot be read: " + why(ex));
        }
        return switch (family) {
            case "debian" -> dpkg();
            case "fedora" -> rpm();
            default ->
                    unread(
                            FILTER,
                            "this system keeps no package database Porelo reads: "
                                    + osRelease
                                    + " names neither Debian, Ubuntu nor Fedora");
        };
    }

    private Feature dpkg() {
        final CommandResult result;
        try {
            result = ask("dpkg-query", "-W", "-f=${db:Status-Abbrev}", FILTER_PACKAGE);
        } catch (CommandException ex) {
            return unread(FILTER, "dpkg-query cannot be run, so the package database is not read");
        }
        if (result.exitCode() == 1 && result.standardError().contains("no packages found")) {
            return state(FILTER, "absent");
        }
        final String abbrev = result.standardOutput();
        if (result.exitCode() != 0 || abbrev.length() < 2) {
            return unread(
                    FILTER,
                    "dpkg-query did not say how "
                            + FILTER_PACKAGE
                            + " stands (exit "
                            + result.exitCode()
                            + ")");
        }
        // Desired action, package status, error flag: "ii " is installed and well.
        final char status = abbrev.charAt(1);
        final boolean error = abbrev.length() > 2 && abbrev.charAt(2) != ' ';
        // Not installed, or removed with its configuration files left ("rc"): either way it is
        // gone.
        if (status == 'n' || status == 'c') {
            return state(FILTER, "absent");
        }
        return status == 'i' && !error ? state(FILTER, "installed") : state(FILTER, "partial");
    }

    private Feature rpm() {
        final CommandResult result;
        try {
            result = ask("rpm", "-q", FILTER_PACKAGE);
        } catch (CommandException ex) {
            return unread(FILTER, "rpm cannot be run, so the package database is not read");
        }
        if (result.exitCode() == 0) {
            return state(FILTER, "installed");
        }
        if (result.exitCode() == 1 && result.standardOutput().contains("is not installed")) {
            return state(FILTER, "absent");
        }
        return unread(
                FILTER,
                "rpm did not say how "
                        + FILTER_PACKAGE
                        + " stands (exit "
                        + result.exitCode()
                        + ")");
    }

    private CommandResult ask(final String... command) {
        return runner.run(
                Command.of(command)
                        .in(Path.of("/"))
                        .withChosenEnvironment(HostForgeLending.HOST_ENVIRONMENT)
                        .withTimeout(limit));
    }

    /** {@code debian} for Debian and Ubuntu, {@code fedora} for Fedora and RHEL, otherwise "". */
    private String packageFamily() throws IOException {
        if (java.nio.file.Files.size(osRelease) > MOST_BYTES)
            throw new IOException(osRelease + " is larger than " + MOST_BYTES + " bytes");
        final String text = java.nio.file.Files.readString(osRelease, StandardCharsets.UTF_8);
        final List<String> names = new ArrayList<>();
        for (final String line : text.split("\n")) {
            if (line.startsWith("ID=") || line.startsWith("ID_LIKE=")) {
                final String value =
                        line.substring(line.indexOf('=') + 1).replace("\"", "").replace("'", "");
                names.addAll(List.of(value.strip().split("\\s+")));
            }
        }
        if (names.contains("debian") || names.contains("ubuntu")) {
            return "debian";
        }
        return names.contains("fedora") || names.contains("rhel") ? "fedora" : "";
    }

    private Feature withHolders(final Feature installed) {
        final Optional<List<FeatureHolder>> found;
        try {
            found = holders.of(installed.name());
        } catch (IOException | RuntimeException ex) {
            return unread(installed.name(), "its holders cannot be read: " + why(ex));
        }
        return new Feature(installed.name(), "installed", null, null, found.orElse(List.of()));
    }

    private String rootsText(final Path file) throws IOException {
        return rootsText(file, attributes);
    }

    private static String rootsText(final Path file, final RootOwnedFile.Attributes attributes)
            throws IOException {
        final byte[] bytes = RootOwnedFile.read(file, MOST_BYTES, attributes, 0);
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IOException("not UTF-8", ex);
        }
    }

    private static Feature state(final String name, final String state) {
        return new Feature(name, state, null, null, List.of());
    }

    private static Feature unread(final String name, final String reason) {
        return new Feature(name, "unread", null, reason, List.of());
    }

    private static String why(final Exception ex) {
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }
}
