package org.fuin.porelo.host;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.SystemProgram;
import org.jspecify.annotations.Nullable;

/** The forge account's checked command line and private HTTP socket. */
final class ProjectRuntime {
    static final Map<String, String> SAFE_ENV =
            Map.of("PATH", "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL", "C");
    static final String ADMIN_SCOPES =
            "write:admin,write:organization,read:user,write:repository,write:package";
    private static final Map<String, String> PERSON_ENV = HostPrograms.ENVIRONMENT;
    private final ProjectFiles files;
    private final HostFiles personFiles;
    private final Commands commands;
    private final Programs programs;
    private final Transfers transfers;
    private final SocketCheck sockets;
    private final ForgeFactory forgeFactory;
    private final HostLimits host;
    private @Nullable ProjectRuntime unbudgeted;

    /** Where a run says what does not stop it; until a command names its own, nowhere. */
    private PrintWriter errors = new PrintWriter(java.io.Writer.nullWriter());

    /** Cuts a command's bound to what the caller's deadlines leave. */
    private Budget budget = timeout -> timeout;

    @FunctionalInterface
    private interface Budget {
        Duration left(Duration timeout) throws IOException;
    }

    @FunctionalInterface
    interface Transfers {
        HostPrograms.Result run(
                List<String> argv,
                java.io.InputStream input,
                java.io.OutputStream output,
                Map<String, String> environment,
                Duration timeout)
                throws IOException;
    }

    @FunctionalInterface
    interface SocketCheck {
        boolean isSocket(Path path) throws IOException;
    }

    @FunctionalInterface
    interface ForgeFactory {
        LocalForge open(Path path, char[] token);

        default LocalForge unauthenticated(Path path) {
            return LocalForge.unauthenticated(path);
        }
    }

    @FunctionalInterface
    interface Commands {
        HostPrograms.Result run(
                List<String> argv, byte[] input, Map<String, String> environment, Duration timeout)
                throws IOException;
    }

    @FunctionalInterface
    interface Programs {
        Path checked(String path);
    }

    /**
     * The installed programs under the host's time factors.
     *
     * @param files The root file tree.
     * @param limits The factors this run of porelo-host read from its host configuration.
     */
    ProjectRuntime(ProjectFiles files, LimitFactors limits) {
        this(files, HostLimits.DEFAULT.under(limits));
    }

    /**
     * The installed programs under the host's configuration.
     *
     * @param files The root file tree.
     * @param host What this run of porelo-host read from its host configuration.
     */
    ProjectRuntime(ProjectFiles files, HostLimits host) {
        this(
                files,
                ProjectRuntime::command,
                ProjectRuntime::program,
                ProjectRuntime::isSocket,
                LocalForge::new,
                ProjectRuntime::transfer,
                new HostFiles(),
                host);
    }

    ProjectRuntime(ProjectFiles files, Commands commands, Programs programs) {
        this(files, commands, programs, ProjectRuntime::isSocket, LocalForge::new);
    }

    private static HostPrograms.Result command(
            List<String> argv, byte[] input, Map<String, String> environment, Duration timeout)
            throws IOException {
        return new HostPrograms(timeout, 1024 * 1024)
                .run(CallerBound.ROOT.command(argv, environment), input, environment);
    }

    private static Path program(String path) {
        return Path.of(path).isAbsolute()
                ? SystemProgram.at(Path.of(path))
                : HostPrograms.program(path);
    }

    private static boolean isSocket(Path path) throws IOException {
        return ((int) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS) & 0170000)
                == 0140000;
    }

    ProjectRuntime(
            ProjectFiles files,
            Commands commands,
            Programs programs,
            SocketCheck sockets,
            ForgeFactory forgeFactory) {
        this(files, commands, programs, sockets, forgeFactory, ProjectRuntime::transfer);
    }

    private static HostPrograms.Result transfer(
            List<String> argv,
            java.io.InputStream input,
            java.io.OutputStream output,
            Map<String, String> environment,
            Duration timeout)
            throws IOException {
        return new HostPrograms(timeout, 1024 * 1024).transfer(argv, input, output, environment);
    }

    /**
     * The installed programs under the host's configuration, for the host's own file tree.
     *
     * @param files The host's file tree.
     * @param host What this run of porelo-host read from its host configuration.
     */
    ProjectRuntime(HostFiles files, HostLimits host) {
        this(
                new ProjectFiles(files.path("/"), 0),
                ProjectRuntime::command,
                ProjectRuntime::program,
                files::isSocket,
                LocalForge::new,
                ProjectRuntime::transfer,
                files,
                host);
    }

    /** An account or group lookup: getent or {@code id -u}. */
    private static final Duration LOOKUP = Duration.ofSeconds(10);

    /** One command as a person or in an account's container, and one transfer or bundle. */
    private static final Duration COMMAND = Duration.ofSeconds(60);

    ProjectRuntime(
            HostFiles files, Commands commands, Programs programs, ForgeFactory forgeFactory) {
        this(
                new ProjectFiles(files.path("/"), 0),
                commands,
                programs,
                files::isSocket,
                forgeFactory,
                ProjectRuntime::transfer,
                files);
    }

    ProjectRuntime(
            HostFiles files,
            Commands commands,
            Programs programs,
            ForgeFactory forgeFactory,
            Transfers transfers) {
        this(
                new ProjectFiles(files.path("/"), 0),
                commands,
                programs,
                files::isSocket,
                forgeFactory,
                transfers,
                files);
    }

    ProjectRuntime(
            ProjectFiles files,
            Commands commands,
            Programs programs,
            SocketCheck sockets,
            ForgeFactory forgeFactory,
            Transfers transfers) {
        this(files, commands, programs, sockets, forgeFactory, transfers, new HostFiles());
    }

    ProjectRuntime(
            ProjectFiles files,
            Commands commands,
            Programs programs,
            SocketCheck sockets,
            ForgeFactory forgeFactory,
            Transfers transfers,
            HostFiles personFiles) {
        this(
                files,
                commands,
                programs,
                sockets,
                forgeFactory,
                transfers,
                personFiles,
                HostLimits.DEFAULT);
    }

    private ProjectRuntime(
            ProjectFiles files,
            Commands commands,
            Programs programs,
            SocketCheck sockets,
            ForgeFactory forgeFactory,
            Transfers transfers,
            HostFiles personFiles,
            HostLimits host) {
        this.host = host;
        this.personFiles = personFiles;
        this.files = files;
        this.transfers = transfers;
        this.commands = commands;
        this.programs = programs;
        this.sockets = sockets;
        this.forgeFactory = forgeFactory;
    }

    /**
     * What a git gets that receives, indexes, sends or bundles a whole repository. By git's own
     * defaults each of its threads holds a file of up to 512 MB in memory, and a few large files at
     * once are more than the service of a follow may take, which the kernel then kills.
     */
    static final List<String> SMALL_MEMORY =
            List.of(
                    "-c",
                    "pack.threads=1",
                    "-c",
                    "core.bigFileThreshold=1m",
                    "-c",
                    "core.deltaBaseCacheLimit=16m",
                    "-c",
                    "pack.windowMemory=32m");

    /** Names the error output of the command that runs, for this runtime and those made of it. */
    void errors(PrintWriter writer) {
        errors = writer;
    }

    /** A folder on disk for what holds a repository's content, which goes when it is closed. */
    ProjectScratch scratch(ProjectFiles held, String prefix) throws IOException {
        return ProjectScratch.make(held, errors, prefix);
    }

    /** All nested project operations share the caller's remaining wall-clock budget. */
    ProjectRuntime until(java.time.Clock clock, java.time.Instant deadline) {
        final ForgeFactory bounded =
                new ForgeFactory() {
                    @Override
                    public LocalForge open(Path socket, char[] token) {
                        return forgeFactory.open(socket, token).until(clock, deadline);
                    }

                    @Override
                    public LocalForge unauthenticated(Path socket) {
                        return forgeFactory.unauthenticated(socket).until(clock, deadline);
                    }
                };
        final ProjectRuntime result =
                new ProjectRuntime(
                        files,
                        (argv, input, environment, timeout) ->
                                commands.run(
                                        argv,
                                        input,
                                        environment,
                                        remaining(clock, deadline, timeout)),
                        programs,
                        sockets,
                        bounded,
                        (argv, input, output, environment, timeout) ->
                                transfers.run(
                                        argv,
                                        input,
                                        output,
                                        environment,
                                        remaining(clock, deadline, timeout)),
                        personFiles,
                        host);
        result.errors = errors;
        result.unbudgeted = unbudgeted();
        result.budget = timeout -> remaining(clock, deadline, budget.left(timeout));
        return result;
    }

    /**
     * Returns the same programs under other time factors.
     *
     * @param factors The factors the copy's limits follow.
     * @return A runtime whose limits, and those of its unbudgeted form, follow them.
     */
    ProjectRuntime limited(LimitFactors factors) {
        return limited(host.under(factors));
    }

    /**
     * Returns the same programs under another host configuration.
     *
     * @param limits The host configuration the copy follows.
     * @return A runtime whose limits and day counts, and those of its unbudgeted form, are these.
     */
    ProjectRuntime limited(HostLimits limits) {
        final ProjectRuntime result =
                new ProjectRuntime(
                        files,
                        commands,
                        programs,
                        sockets,
                        forgeFactory,
                        transfers,
                        personFiles,
                        limits);
        result.errors = errors;
        result.unbudgeted = unbudgeted == null ? null : unbudgeted.limited(limits);
        result.budget = budget;
        return result;
    }

    /**
     * Returns the time factors this run of porelo-host read from its host configuration.
     *
     * @return The factors every limit of porelo-host follows.
     */
    LimitFactors limits() {
        return host.factors();
    }

    /**
     * Returns what this run of porelo-host read from its host configuration.
     *
     * @return Its factors, how many days a task certificate and a lent token hold, and how large a
     *     fetch may grow.
     */
    HostLimits host() {
        return host;
    }

    private static Duration remaining(
            java.time.Clock clock, java.time.Instant deadline, Duration timeout)
            throws IOException {
        final Duration left = Duration.between(clock.instant(), deadline);
        if (left.isNegative() || left.isZero()) {
            throw new IOException("The host operation exhausted its deadline");
        }
        return timeout.isZero() || left.compareTo(timeout) < 0 ? left : timeout;
    }

    HostPrograms.Result run(
            List<String> argv, byte[] input, Map<String, String> environment, Duration timeout)
            throws IOException {
        return commands.run(argv, input, environment, timeout);
    }

    HostPrograms.Result stream(
            List<String> argv,
            java.io.InputStream input,
            java.io.OutputStream output,
            Map<String, String> environment,
            Duration timeout)
            throws IOException {
        return transfers.run(argv, input, output, environment, timeout);
    }

    ProjectFiles files() {
        return files;
    }

    HostPrograms.Result collect(
            List<String> argv, Map<String, String> environment, Duration timeout)
            throws IOException {
        // Commit inventories have no size bound in the predecessor; stderr remains bounded.
        final var output = new java.io.ByteArrayOutputStream();
        final var result =
                transfers.run(
                        argv, java.io.InputStream.nullInputStream(), output, environment, timeout);
        return new HostPrograms.Result(
                result.exitCode(), output.toString(java.nio.charset.StandardCharsets.UTF_8));
    }

    HostPrograms.Result privateFiles(
            List<String> argv, byte[] input, Map<String, String> environment, Duration timeout)
            throws IOException {
        // Git creates a directory tree: its fixed script sets the mask before any child writes.
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                programs.checked("/usr/bin/sh").toString(),
                                "-c",
                                "umask 077; exec \"$@\"",
                                "porelo-project"));
        command.addAll(argv);
        return commands.run(command, input, environment, timeout);
    }

    /**
     * What git records when a pack or its index met the bound, in the C locale every environment
     * here sets. What central said is recorded as another message, its quotes escaped.
     */
    private static final Pattern FILE_TOO_LARGE =
            Pattern.compile(
                    ".*\"event\":\"error\".*\"msg\":\"(?:write error|sha1 file '[^\"]*' write error):"
                            + " File too large\".*");

    /** A fetch from the central forge that grew to the host's bound and was ended. */
    static final class FetchTooLarge extends HostRefusal {
        private FetchTooLarge(String repository, long bytes) {
            super(
                    69,
                    "the fetch of "
                            + repository
                            + " from the central forge was ended at "
                            + BigDecimal.valueOf(bytes)
                                    .divide(BigDecimal.valueOf(HostLimits.GIGABYTE))
                                    .stripTrailingZeros()
                                    .toPlainString()
                            + " GB; "
                            + HostLimits.FETCH_GIGABYTES
                            + " in "
                            + HostLimits.FILE
                            + " sets this size");
        }
    }

    /**
     * The most refs a host takes from one repository at the central forge: room for a project whose
     * forge lists two for each of 200,000 pull requests. The local forge keeps a file for each it
     * is sent.
     */
    private static final int MOST_REFS = 500_000;

    /** Listing so many refs of a copy. */
    private static final Duration LISTING = Duration.ofSeconds(30);

    /**
     * Runs a git command that brings a repository from the central forge, no file of it larger than
     * the host allows. What git receives stays one pack, so the bound on a file holds the transfer.
     *
     * <p>More than a few refs are brought by a clone, which writes them into one file too; a fetch
     * makes a file for each. A clone ends with the folder it makes.
     *
     * @param repository The repository's name, for the refusal.
     * @param git The checked git and its arguments.
     * @throws FetchTooLarge When the fetch met the bound.
     */
    HostPrograms.Result fromCentral(
            String repository, List<String> git, Map<String, String> environment, Duration timeout)
            throws IOException {
        final long bytes = host.fetchBytes();
        // Ignored, the signal of the bound leaves the writer an error to name; git reports a writer
        // the signal ended with the words of any other failure. The error is read from git's own
        // record, since central can write any line on the standard error.
        try (var record = scratch(files, ProjectScratch.FETCH)) {
            final Path events = record.folder().resolve("events");
            final Map<String, String> recorded = new java.util.LinkedHashMap<>(environment);
            recorded.put("GIT_TRACE2_EVENT", events.toString());
            recorded.putAll(record.environment());
            final HostPrograms.Result result =
                    commands.run(bounded(git, bytes), new byte[0], recorded, timeout);
            if (result.exitCode() != 0 && Files.exists(events)) {
                try (var lines = Files.lines(events, StandardCharsets.ISO_8859_1)) {
                    if (lines.anyMatch(FILE_TOO_LARGE.asMatchPredicate())) {
                        throw new FetchTooLarge(repository, bytes);
                    }
                }
            }
            if (result.exitCode() == 0 && git.contains("clone")) {
                countRefs(repository, git.getFirst(), git.getLast(), record);
            }
            return result;
        }
    }

    /** Refuses a clone with more refs than a host takes, reading no more of them than that. */
    private void countRefs(String repository, String git, String clone, ProjectScratch scratch)
            throws IOException {
        final Map<String, String> environment = new java.util.LinkedHashMap<>(SAFE_ENV);
        environment.putAll(scratch.environment());
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_CONFIG_SYSTEM", "/dev/null");
        final HostPrograms.Result listed =
                run(
                        List.of(
                                git,
                                "--git-dir=" + clone,
                                "for-each-ref",
                                "--count=" + (MOST_REFS + 1),
                                "--format=."),
                        new byte[0],
                        environment,
                        limits().machines(LISTING));
        if (listed.exitCode() != 0) {
            throw new HostRefusal(
                    69, "the refs of " + repository + " from the central forge could not be read");
        }
        if (listed.output().lines().count() > MOST_REFS) {
            throw new HostRefusal(
                    69,
                    repository
                            + " at the central forge has more than "
                            + MOST_REFS
                            + " refs, the most a host takes");
        }
    }

    private List<String> bounded(List<String> git, long bytes) {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                programs.checked("/usr/bin/sh").toString(),
                                "-c",
                                "umask 077; trap '' XFSZ; exec \"$@\"",
                                "porelo-project",
                                personProgram("/usr/bin/prlimit").toString(),
                                "--fsize=" + bytes,
                                "--",
                                git.getFirst(),
                                "-c",
                                "fetch.unpackLimit=1"));
        command.addAll(git.subList(1, git.size()));
        return command;
    }

    record Account(String login, long uid, String home) {
        List<String> switched(Path runuser, Path env, List<String> arguments) {
            final String runtime = "/run/user/" + uid;
            final List<String> result =
                    new ArrayList<>(
                            List.of(
                                    runuser.toString(),
                                    "-u",
                                    login,
                                    "--",
                                    env.toString(),
                                    "-C",
                                    "/",
                                    "HOME=" + home,
                                    "XDG_RUNTIME_DIR=" + runtime,
                                    "DBUS_SESSION_BUS_ADDRESS=unix:path=" + runtime + "/bus"));
            result.addAll(arguments);
            return result;
        }
    }

    @Nullable Account find(String login) {
        final Account account = lookup(login, PERSON_ENV);
        if (account != null && account.uid() == 0) {
            throw new HostRefusal(69, "a required account is root or has no usable absolute home");
        }
        return account;
    }

    private @Nullable Account lookup(String login, Map<String, String> environment) {
        final String[] fields = passwd(login, environment);
        return fields == null ? null : new Account(login, Long.parseLong(fields[2]), fields[5]);
    }

    private String @Nullable [] passwd(String login, Map<String, String> environment) {
        final HostPrograms.Result result;
        try {
            result =
                    commands.run(
                            List.of("/usr/bin/getent", "passwd", login),
                            new byte[0],
                            environment,
                            Duration.ZERO);
        } catch (java.io.IOException ex) {
            throw new HostRefusal(69, "a required service or person account is missing");
        }
        if (result.exitCode() == 2) {
            return null;
        }
        final List<String> lines = result.output().lines().toList();
        final String[] fields = lines.size() == 1 ? lines.getFirst().split(":", -1) : new String[0];
        if (result.exitCode() != 0
                || fields.length != 7
                || !fields[0].equals(login)
                || !fields[2].matches("[0-9]{1,10}")
                || Long.parseLong(fields[2]) >= 4294967295L) {
            throw new HostRefusal(69, "a required service or person account is missing");
        }
        return fields;
    }

    @Nullable String gateLogin(String login) throws IOException {
        if (!login.matches("[a-z][a-z0-9_-]{0,31}")) return null;
        final String[] fields = passwd(login, PERSON_ENV);
        if (fields == null
                || Long.parseLong(fields[2]) < 1000
                || !login.matches("[a-z][a-z0-9_-]{0,31}")
                || !Set.of("/bin/bash", "/bin/sh", "/bin/zsh", "/usr/bin/bash", "/usr/bin/zsh")
                        .contains(fields[6])) {
            return null;
        }
        final HostPrograms.Result group =
                commands.run(
                        List.of("/usr/bin/getent", "group", "porelo-people"),
                        new byte[0],
                        PERSON_ENV,
                        limits().machines(LOOKUP));
        final String[] people = group.output().strip().split(":", -1);
        if (group.exitCode() != 0 || people.length != 4 || !people[0].equals("porelo-people")) {
            return null;
        }
        return people[2].equals(fields[3])
                        || Arrays.asList(people[3].split(",", -1)).contains(login)
                ? login
                : null;
    }

    Account required(String login) {
        final Account account = find(login);
        if (account == null) {
            throw new HostRefusal(69, "a required service or person account is missing");
        }
        if (account.uid() == 0
                || !account.home().startsWith("/")
                || !java.nio.file.Path.of(account.home())
                        .normalize()
                        .toString()
                        .equals(account.home())) {
            throw new HostRefusal(69, "a required account is root or has no usable absolute home");
        }
        return account;
    }

    boolean available(String name) {
        try {
            programs.checked(name);
            return true;
        } catch (UncheckedIOException ex) {
            if (ex.getCause() instanceof SystemProgram.Missing) {
                return false;
            }
            throw new HostRefusal(69, "cannot inspect required program " + name);
        }
    }

    List<String> switched(Account account, List<String> arguments) {
        return account.switched(personProgram("runuser"), personProgram("env"), arguments);
    }

    Path personProgram(String name) {
        try {
            return programs.checked(name);
        } catch (UncheckedIOException ex) {
            if (ex.getCause() instanceof SystemProgram.Missing) {
                throw new HostRefusal(69, name + " is missing from the fixed PATH");
            }
            throw new HostRefusal(69, "cannot inspect required program " + name);
        }
    }

    void require(String... names) {
        for (String name : names) {
            if (!available(name)) {
                throw new HostRefusal(69, name + " is missing from the fixed PATH");
            }
        }
    }

    String command(List<String> arguments, int... accepted) {
        try {
            final HostPrograms.Result result =
                    commands.run(arguments, new byte[0], PERSON_ENV, limits().machines(COMMAND));
            final String name = Path.of(arguments.getFirst()).getFileName().toString();
            if (!name.equals("systemctl")) {
                return checkedResult(name, result, accepted);
            }
            // Of a unit that does not start, the call and what systemd said are the way to why.
            try {
                return checkedResult(
                        name + " " + String.join(" ", arguments.subList(1, arguments.size())),
                        result,
                        accepted);
            } catch (HostRefusal ex) {
                throw new HostRefusal(ex.exitCode(), ex.getMessage() + result.words());
            }
        } catch (IOException ex) {
            throw incomplete(Path.of(arguments.getFirst()).getFileName().toString(), ex);
        }
    }

    private static HostRefusal incomplete(String name, IOException failure) {
        return new HostRefusal(
                69, name + " failed to complete (" + HostPrograms.failureKind(failure) + ")");
    }

    /**
     * Stops a person's user manager, waiting for as long as systemd itself may take: the manager's
     * own stop timeout and the ordinary bound of a command after it, under the machines factor and
     * within the caller's deadline.
     *
     * @param uid The person's uid.
     * @throws HostRefusal When the stop fails, or naming the unit and the bound waited when it does
     *     not end within it.
     */
    void stopManager(long uid) {
        require("systemctl");
        final String unit = "user@" + uid + ".service";
        final Duration own = stopTimeout(unit);
        try {
            final Duration bound = budget.left(limits().machines(own.plus(COMMAND)));
            final HostPrograms.Result result;
            try {
                result =
                        commands.run(
                                List.of("systemctl", "stop", unit), new byte[0], PERSON_ENV, bound);
            } catch (IOException ex) {
                if (!HostPrograms.timedOut(ex)) {
                    throw ex;
                }
                throw new HostRefusal(
                        69,
                        "systemctl stop "
                                + unit
                                + " did not end within "
                                + bound.toSeconds()
                                + " seconds");
            }
            checkedResult("systemctl", result);
        } catch (IOException ex) {
            throw incomplete("systemctl", ex);
        }
    }

    /** A unit's own stop timeout, or zero when it has none or it cannot be read. */
    private Duration stopTimeout(String unit) {
        try {
            final HostPrograms.Result shown =
                    commands.run(
                            List.of(
                                    "systemctl",
                                    "show",
                                    "--property=TimeoutStopUSec",
                                    "--value",
                                    unit),
                            new byte[0],
                            PERSON_ENV,
                            limits().machines(COMMAND));
            final Duration own = shown.exitCode() == 0 ? SystemdSpan.parse(shown.output()) : null;
            return own == null ? Duration.ZERO : own;
        } catch (IOException ex) {
            // The stop still runs, under the ordinary bound, and says itself what fails.
            return Duration.ZERO;
        }
    }

    private static String checkedResult(String name, HostPrograms.Result result, int... accepted) {
        for (int code : accepted.length == 0 ? new int[] {0} : accepted) {
            if (result.exitCode() == code) {
                return result.output();
            }
        }
        throw new HostRefusal(69, name + " failed (exit " + result.exitCode() + ")");
    }

    private Account account(String account) throws IOException {
        final HostPrograms.Result uid =
                commands.run(
                        List.of("/usr/bin/id", "-u", account),
                        new byte[0],
                        SAFE_ENV,
                        limits().machines(LOOKUP));
        final String number = uid.output().strip();
        if (uid.exitCode() != 0 || !number.matches("[1-9][0-9]*")) {
            throw new HostRefusal(
                    69, "the forge's account " + account + " is not known, or is root");
        }
        final Path bus = files.at("/run/user/" + number + "/bus");
        boolean socket = false;
        try {
            socket = sockets.isSocket(bus);
        } catch (IOException ex) {
            socket = false;
        }
        if (!socket) {
            throw new HostRefusal(
                    69,
                    "the user manager of "
                            + account
                            + " has no session bus at /run/user/"
                            + number
                            + "/bus");
        }
        final HostPrograms.Result passwd =
                commands.run(
                        List.of("/usr/bin/getent", "passwd", account),
                        new byte[0],
                        SAFE_ENV,
                        limits().machines(LOOKUP));
        final String[] fields = passwd.output().strip().split(":", -1);
        if (passwd.exitCode() != 0 || fields.length != 7 || !fields[0].equals(account)) {
            throw new HostRefusal(
                    69, "the forge's account " + account + " is not known, or is root");
        }
        final String home = fields[5];
        if (!home.startsWith("/")
                || home.equals("/")
                || !Path.of(home).normalize().toString().equals(home)) {
            throw new HostRefusal(
                    69, "the forge's account " + account + " has no usable absolute home");
        }
        return new Account(account, Long.parseLong(number), home);
    }

    private List<String> execCommand(String account, List<String> arguments, boolean interactive)
            throws IOException {
        return containerCommand(account(account), arguments, SAFE_ENV, interactive);
    }

    private HostPrograms.Result container(
            Account account, List<String> arguments, Map<String, String> environment)
            throws IOException {
        return commands.run(
                containerCommand(account, arguments, environment, false),
                new byte[0],
                environment,
                limits().machines(COMMAND));
    }

    private List<String> containerCommand(
            Account account,
            List<String> arguments,
            Map<String, String> environment,
            boolean interactive) {
        final boolean person = environment.equals(PERSON_ENV);
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                (person
                                                ? personProgram("podman")
                                                : programs.checked("/usr/bin/podman"))
                                        .toString(),
                                "exec"));
        if (interactive) {
            command.add("-i");
        }
        command.add("forgejo");
        command.addAll(arguments);
        return person
                ? switched(account, command)
                : account.switched(
                        programs.checked("/usr/sbin/runuser"),
                        programs.checked("/usr/bin/env"),
                        command);
    }

    private static List<String> adminArguments(List<String> arguments) {
        final List<String> command = new ArrayList<>(List.of("forgejo", "admin", "user"));
        command.addAll(arguments);
        return command;
    }

    HostPrograms.Result exec(String account, List<String> arguments) throws IOException {
        return exec(account, arguments, limits().machines(COMMAND));
    }

    HostPrograms.Result exec(String account, List<String> arguments, Duration timeout)
            throws IOException {
        return commands.run(execCommand(account, arguments, false), new byte[0], SAFE_ENV, timeout);
    }

    /**
     * Waits until the forge has looked at every push it took. It starts a push's workflow runs only
     * then, by the repository's Actions setting of that moment.
     */
    void settleForge(String account) throws IOException {
        final HostPrograms.Result settled;
        try {
            settled = exec(account, List.of("forgejo", "manager", "flush-queues"));
        } catch (IOException ex) {
            if (!HostPrograms.timedOut(ex)) {
                throw ex;
            }
            throw new HostRefusal(
                    69, "the local forge did not finish with its pushes within the time limit");
        }
        if (settled.exitCode() != 0) {
            throw new HostRefusal(
                    69,
                    "the local forge could not finish with its pushes (exit "
                            + settled.exitCode()
                            + ")");
        }
    }

    /**
     * Prints whether a push into the repository in folder {@code $2} runs, going through the
     * processes in {@code $1}. It fails where it does not find itself there, since it would then
     * find no push either, and takes a process it cannot look into for one that runs.
     */
    static final String RUNNING_PUSH =
            """
            found=
            for process in "$1"/[0-9]*; do
              if line=$(tr '\\0' ' ' 2>/dev/null < "$process/cmdline"); then
                case "$line" in *receive-pack*) ;; *) continue ;; esac
                found=yes
              else
                [ -d "$process" ] || continue
                echo running
                exit 0
              fi
              if folder=$(readlink "$process/cwd"); then
                [ "$folder" = "$2" ] || continue
              else
                [ -d "$process" ] || continue
              fi
              echo running
              exit 0
            done
            [ -n "$found" ] && echo none
            """;

    /**
     * Returns whether the forge still takes a push into a repository. Archiving it ends none that
     * began before, and {@link #settleForge} does not wait for one.
     *
     * @throws HostRefusal When the forge's processes cannot be looked at.
     */
    boolean takesPush(String account, String project, String name) {
        final String unknown =
                "cannot tell whether a push into " + project + "/" + name + " still runs";
        final HostPrograms.Result looked;
        try {
            looked =
                    exec(
                            account,
                            List.of(
                                    "sh",
                                    "-c",
                                    RUNNING_PUSH,
                                    "sh",
                                    "/proc",
                                    stored(project, name)));
        } catch (IOException ex) {
            throw new HostRefusal(69, unknown + " (" + HostPrograms.failureKind(ex) + ")");
        }
        final String answer = looked.output().strip();
        if (looked.exitCode() != 0 || !Set.of("running", "none").contains(answer)) {
            throw new HostRefusal(69, unknown + " (exit " + looked.exitCode() + ")");
        }
        return answer.equals("running");
    }

    /** The same commands outside any caller's deadline: for cleanup that must still happen. */
    ProjectRuntime unbudgeted() {
        return unbudgeted == null ? this : unbudgeted;
    }

    HostPrograms.Result exec(String account, List<String> arguments, java.io.InputStream input)
            throws IOException {
        return transfers.run(
                execCommand(account, arguments, true),
                input,
                java.io.OutputStream.nullOutputStream(),
                SAFE_ENV,
                limits().machines(COMMAND));
    }

    /** Runs a command in the forge whose output is as long as a repository's history. */
    HostPrograms.Result collect(String account, List<String> arguments, byte[] input)
            throws IOException {
        final var output = new java.io.ByteArrayOutputStream();
        final var result =
                transfers.run(
                        execCommand(account, arguments, true),
                        new java.io.ByteArrayInputStream(input),
                        output,
                        SAFE_ENV,
                        limits().machines(COMMAND));
        return new HostPrograms.Result(
                result.exitCode(), output.toString(java.nio.charset.StandardCharsets.UTF_8));
    }

    void bundle(String account, Path copy, java.io.OutputStream output) throws IOException {
        final var argv =
                new ArrayList<>(
                        List.of(
                                programs.checked("/usr/sbin/runuser").toString(),
                                "-u",
                                account,
                                "--",
                                programs.checked("/usr/bin/env").toString(),
                                "-C",
                                "/",
                                programs.checked("/usr/bin/git").toString()));
        argv.addAll(SMALL_MEMORY);
        argv.addAll(List.of("--git-dir=" + copy, "bundle", "create", "-", "refs/heads/main"));
        if (transfers
                        .run(
                                argv,
                                java.io.InputStream.nullInputStream(),
                                output,
                                SAFE_ENV,
                                limits().machines(COMMAND))
                        .exitCode()
                != 0) {
            throw new HostRefusal(69, "the verified copy could not be read");
        }
    }

    /** Streams the forge copy's main as a bundle, read inside the forge as its account. */
    void exportMain(String account, String project, String name, java.io.OutputStream output)
            throws IOException {
        if (transfers
                        .run(
                                execCommand(
                                        account,
                                        readCommand(
                                                project,
                                                name,
                                                "bundle",
                                                "create",
                                                "-",
                                                "refs/heads/main"),
                                        false),
                                java.io.InputStream.nullInputStream(),
                                output,
                                SAFE_ENV,
                                limits().machines(COMMAND))
                        .exitCode()
                != 0) {
            throw new HostRefusal(69, "the local forge could not read " + project + "/" + name);
        }
    }

    LocalForge open(Path socket, char[] token) {
        return forgeFactory.open(socket, token);
    }

    Path checked(String path) {
        return programs.checked(path);
    }

    HostPrograms.Result admin(String account, String... arguments) throws IOException {
        return exec(account, adminArguments(List.of(arguments)));
    }

    private static List<String> tokenArguments(String username, String name, String scopes) {
        return List.of(
                "generate-access-token",
                "--username",
                username,
                "--token-name",
                name,
                "--scopes",
                scopes,
                "--raw");
    }

    char[] token(String account, String username, String scopes) throws IOException {
        return token(account, username, tokenName("porelo-host-forge-project-"), scopes);
    }

    static String tokenName(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "");
    }

    /** Makes a token under a name its caller deletes it by. */
    char[] token(String account, String username, String name, String scopes) throws IOException {
        final HostPrograms.Result made =
                admin(account, tokenArguments(username, name, scopes).toArray(String[]::new));
        final String value = made.output().strip();
        if (made.exitCode() != 0 || !value.matches("[0-9a-f]{40}")) {
            throw new HostRefusal(
                    69,
                    "Forgejo made no token for " + username + " (exit " + made.exitCode() + ")");
        }
        return value.toCharArray();
    }

    /**
     * An administrator of the forge, whose token ends when the session closes, outside this
     * runtime's deadline too.
     */
    Session projectSession(Map<String, String> values, Path conf) throws IOException {
        final String account =
                ProjectRecords.setting(values, "account", ProjectRecords.ACCOUNT, conf, 69);
        final Path socket =
                java.util.Objects.requireNonNull(
                        forgeSocket(account, false), "A required forge account has a socket path");
        final String name = tokenName("porelo-host-forge-project-");
        final char[] credential = token(account, "porelo-admin", name, ADMIN_SCOPES);
        try {
            return new Session(
                    account,
                    name,
                    forgeFactory.open(socket, credential),
                    unbudgeted().forgeFactory.open(socket, credential),
                    this);
        } finally {
            Arrays.fill(credential, '\0');
        }
    }

    boolean forgeGone(Map<String, String> values, Path conf) throws IOException {
        final String account =
                ProjectRecords.setting(values, "account", ProjectRecords.ACCOUNT, conf, 69);
        final Path socket = forgeSocket(account, true);
        if (socket == null) {
            return true;
        }
        try (LocalForge forge = forgeFactory.unauthenticated(socket)) {
            return !forge.answers();
        }
    }

    private @org.jspecify.annotations.Nullable Path forgeSocket(
            String account, boolean missingAllowed) throws IOException {
        final HostPrograms.Result passwd =
                commands.run(
                        List.of("/usr/bin/getent", "passwd", account),
                        new byte[0],
                        SAFE_ENV,
                        limits().machines(LOOKUP));
        if (missingAllowed && passwd.exitCode() == 2) {
            return null;
        }
        final String[] fields = passwd.output().strip().split(":", -1);
        if (passwd.exitCode() != 0 || fields.length != 7 || !fields[2].matches("[0-9]+")) {
            throw new HostRefusal(69, "the forge account is missing");
        }
        return files.at("/run/user/" + fields[2] + "/porelo-forge/http.sock");
    }

    HostPrograms.Result inventory(String account, String project, String name) throws IOException {
        return collect(
                execCommand(account, readCommand(project, name, "rev-list", "--all"), false),
                SAFE_ENV,
                limits().machines(COMMAND));
    }

    /** Every ref of a repository on this host's forge, one line each: its object and its name. */
    HostPrograms.Result refs(String account, String project, String name) throws IOException {
        return collect(
                execCommand(
                        account,
                        readCommand(project, name, "for-each-ref", ProjectLanding.REF_FORMAT),
                        false),
                SAFE_ENV,
                limits().machines(COMMAND));
    }

    HostPrograms.Result read(String account, String project, String name, String... arguments)
            throws IOException {
        return exec(account, readCommand(project, name, arguments));
    }

    /** The folder of a repository inside the forge's container. */
    private static String stored(String project, String name) {
        return "/var/lib/gitea/git/repositories/"
                + project
                + "/"
                + name.toLowerCase(java.util.Locale.ROOT)
                + ".git";
    }

    private static List<String> readCommand(String project, String name, String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(SMALL_MEMORY);
        command.add("--git-dir=" + stored(project, name));
        command.addAll(List.of(arguments));
        return command;
    }

    record Configuration(String account, List<String> identities) {}

    @Nullable Configuration configuration(String user) {
        final List<String> values = values("account");
        if (values.isEmpty() || values.equals(List.of(""))) {
            return null;
        }
        if (values.size() != 1 || !values.getFirst().matches("[a-z_][a-z0-9_-]{0,31}")) {
            throw new HostRefusal(69, "forge.conf names no single valid account");
        }
        final List<String> agents = values("agents");
        if (agents.size() > 1) {
            throw new HostRefusal(69, "forge.conf names no valid agent list");
        }
        final List<String> identities = new ArrayList<>(List.of(user, "porelo-" + user));
        if (!agents.isEmpty() && !agents.getFirst().isEmpty()) {
            for (String agent : agents.getFirst().split(",", -1)) {
                if (!agent.matches(HostRecords.USER)) {
                    throw new HostRefusal(69, "forge.conf names no valid agent list");
                }
                identities.add(agent + "-" + user);
            }
        }
        if (new HashSet<>(identities).size() != identities.size()) {
            throw new HostRefusal(69, "forge.conf repeats an identity");
        }
        required(values.getFirst());
        require("runuser", "podman");
        return new Configuration(values.getFirst(), List.copyOf(identities));
    }

    private List<String> values(String key) {
        return personFiles
                .read("/etc/porelo-host/forge.conf")
                .lines()
                .filter(line -> line.startsWith(key + "="))
                .map(line -> line.substring(key.length() + 1))
                .toList();
    }

    Session session(String user) {
        return session(user, "");
    }

    Session session(String user, String scopes) {
        final Configuration config =
                java.util.Objects.requireNonNull(
                        configuration(user), "A forge session follows an enabled configuration");
        final String account = config.account();
        final Path socket = personEndpoint(config);
        final String name =
                "porelo-host-forge-admin-" + UUID.randomUUID().toString().replace("-", "");
        final String token =
                forgeCommand(
                                account,
                                tokenArguments(
                                        "porelo-admin",
                                        name,
                                        "write:admin" + (scopes.isEmpty() ? "" : "," + scopes)))
                        .strip();
        if (!token.matches("[0-9a-f]{40}")) {
            throw new HostRefusal(69, "Forgejo made no valid access token");
        }
        final char[] credential = token.toCharArray();
        try {
            return new Session(account, name, forgeFactory.open(socket, credential), this);
        } finally {
            Arrays.fill(credential, '\0');
        }
    }

    Path personEndpoint(Configuration config) {
        final String account = config.account();
        if (!account.matches("[a-z][a-z0-9-]{0,31}")) {
            throw new HostRefusal(69, "forge.conf names no valid account");
        }
        final var entry = find(account);
        if (entry == null) {
            throw new HostRefusal(69, "the forge account is missing");
        }
        return personFiles.path("/run/user/" + entry.uid() + "/porelo-forge/http.sock");
    }

    private String forgeCommand(String account, List<String> arguments) {
        require("runuser", "env");
        final var entry = required(account);
        final String bus = "/run/user/" + entry.uid() + "/bus";
        if (!personFiles.isSocket(personFiles.path(bus))) {
            throw new HostRefusal(
                    69, "the user manager of " + account + " has no session bus at " + bus);
        }
        try {
            return checkedResult(
                    "runuser", container(entry, adminArguments(arguments), PERSON_ENV));
        } catch (IOException ex) {
            throw new HostRefusal(
                    69, "runuser failed to complete (" + HostPrograms.failureKind(ex) + ")");
        }
    }

    String namedToken(String account, String identity, String scopes, String name) {
        final String value = forgeCommand(account, tokenArguments(identity, name, scopes)).strip();
        if (!value.matches("[0-9a-f]{40}")) {
            throw new HostRefusal(69, "Forgejo made no valid access token");
        }
        return value;
    }

    void lock(String user, Runnable removeDelivery) {
        final Configuration config = configuration(user);
        final List<HostRefusal> errors = new ArrayList<>();
        try {
            removeDelivery.run();
        } catch (HostRefusal error) {
            errors.add(error);
        }
        if (config == null) {
            if (!errors.isEmpty()) {
                throw errors.getFirst();
            }
            return;
        }
        try (Session session = session(user)) {
            final String[] lines = forgeCommand(session.account, List.of("list")).split("\\R");
            if (lines.length == 0 || !lines[0].matches("ID\\s+Username\\s+Email\\b.*")) {
                throw new HostRefusal(69, "Forgejo answered no valid user list");
            }
            final Set<String> users = new HashSet<>();
            for (int i = 1; i < lines.length; i++) {
                final String[] fields = lines[i].strip().split("\\s+");
                if (fields.length < 3 || !fields[0].matches("[0-9]+")) {
                    throw new HostRefusal(69, "Forgejo answered no valid user list");
                }
                users.add(fields[1]);
            }
            for (String identity : config.identities()) {
                if (users.contains(identity)) {
                    try {
                        session.revoke(identity);
                    } catch (HostRefusal error) {
                        errors.add(error);
                    }
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new HostRefusal(
                    errors.getFirst().exitCode(),
                    String.join(
                            "; ",
                            errors.stream()
                                    .map(error -> String.valueOf(error.getMessage()))
                                    .toList()));
        }
    }

    static final class Session implements AutoCloseable {
        private final String account;
        private final String name;
        private final LocalForge client;
        private final LocalForge closing;
        private final ProjectRuntime runtime;

        Session(String account, String name, LocalForge client, ProjectRuntime runtime) {
            this(account, name, client, client, runtime);
        }

        /**
         * @param closing The client that takes the session's token away.
         */
        private Session(
                String account,
                String name,
                LocalForge client,
                LocalForge closing,
                ProjectRuntime runtime) {
            this.account = account;
            this.name = name;
            this.client = client;
            this.closing = closing;
            this.runtime = runtime;
        }

        String token(String identity, String scopes, String tokenName) {
            return runtime.namedToken(account, identity, scopes, tokenName);
        }

        void dropMatching(String identity, java.util.function.Predicate<String> selected) {
            try {
                client.dropMatching(identity, selected);
            } catch (LocalForge.Refusal ex) {
                throw new HostRefusal(
                        69,
                        java.util.Objects.requireNonNull(
                                ex.getMessage(), "Forge failures carry safe diagnostics"));
            }
        }

        LocalForge forge() {
            return client;
        }

        List<String> drop(String identity, @Nullable Set<String> names) {
            return drop(client, identity, names);
        }

        private static List<String> drop(
                LocalForge client, String identity, @Nullable Set<String> names) {
            try {
                return client.dropNamed(identity, names);
            } catch (LocalForge.Refusal ex) {
                throw new HostRefusal(
                        69,
                        java.util.Objects.requireNonNull(
                                ex.getMessage(), "The forge client supplies safe diagnostics"));
            }
        }

        void revoke(String identity) {
            try {
                client.requestUser(
                        "PATCH",
                        identity,
                        200,
                        Map.of("login_name", identity, "source_id", 0, "prohibit_login", true));
            } catch (LocalForge.Refusal ex) {
                throw new HostRefusal(
                        69,
                        java.util.Objects.requireNonNull(
                                ex.getMessage(), "The forge client supplies safe diagnostics"));
            }
            drop(identity, null);
        }

        @Override
        public void close() {
            // An interrupted thread can ask the forge nothing, and the token must still go.
            final boolean interrupted = Thread.interrupted();
            try {
                drop(closing, "porelo-admin", Set.of(name));
            } finally {
                client.close();
                if (closing != client) {
                    closing.close();
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
