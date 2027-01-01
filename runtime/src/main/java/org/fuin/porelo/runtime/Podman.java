package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.ExecWay;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.IdentityState;
import org.jspecify.annotations.Nullable;

/**
 * The subset of podman Porelo drives.
 *
 * <p>The command line is used rather than the REST API. It is the interface podman documents for
 * humans and keeps working across versions, it needs no socket to be running, and it behaves the
 * same rootless as rooted. The cost is parsing output, which is why every query asks for an
 * explicit format instead of scraping the default table.
 */
public class Podman
        implements org.fuin.porelo.runtime.container.TaskProcesses,
                org.fuin.porelo.runtime.container.ContainerRuntime {

    private final CommandRunner runner;

    private final String executable;

    private final @Nullable Path networkConfiguration;

    /**
     * The system property that names the program started in place of podman, for a test.
     *
     * <p>Most commands go through the runner, which a test fakes. An agent's run, a file's read and
     * write and the root steps start their process themselves, so a unit test reached the
     * developer's real podman, and failed where there is none, as in a Porelo task. A test names a
     * stand-in instead.
     */
    public static final String NAMED = "porelo.podman";

    /**
     * What every start in a task is given last, so no shell it runs through reads a file the task
     * wrote: a non-interactive bash reads the file {@code BASH_ENV} names and an interactive sh the
     * one {@code ENV} names, and both read nothing when the name is empty.
     */
    public static final List<String> NO_START_FILES =
            List.of("--env", "BASH_ENV=", "--env", "ENV=");

    /**
     * The out-of-memory score of everything in a task: above porelod's 100 and the 200 of what it
     * starts, so the kernel ends a task's process first when the person's memory bound is hit.
     */
    static final String TASK_OOM_SCORE = "300";

    /**
     * Takes the score, then becomes the command. A process started by {@code podman exec} has its
     * caller's score, never the container's. Standard error is put away first, so a kernel that
     * refuses the score adds no line to the command's output.
     */
    static final String FIRST_TO_GO =
            "echo " + TASK_OOM_SCORE + " 2>/dev/null >/proc/self/oom_score_adj; exec \"$@\"";

    /** A name the shell hands on to what it starts; it drops a variable of any other name. */
    static final Pattern SHELL_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** The agent's user in a task's container: what every exec runs as unless it is Porelo's. */
    public static final String AGENT_USER = "agent";

    /** The container's root: Porelo's own execs, among them every tmux call. */
    public static final String ROOT_USER = "root";

    /**
     * Returns the start of every exec in a task's container, its user always named.
     *
     * <p><strong>The only place an exec is spelled.</strong> A task's container is created as root,
     * so an exec that named no user would run as root, with the two capabilities the container adds
     * back. A test reads this source and fails on any other exec.
     *
     * @param way How a command is run in this container.
     * @param user {@link #AGENT_USER} or {@link #ROOT_USER}.
     * @param options Options of the exec.
     * @param container The container.
     * @param command The program and its arguments.
     * @return The arguments, without the executable.
     * @throws ContainerException Where the container's runtime starts no command.
     */
    static List<String> exec(
            final ExecWay way,
            final String user,
            final List<String> options,
            final String container,
            final List<String> command) {
        if (way == ExecWay.NONE) {
            throw new ContainerException(
                    "the runtime of the container " + container + " starts no command in it");
        }
        final boolean named = way == ExecWay.NAMES_USERS;
        // Root is named on the way that has no users too: that exec knows nobody else.
        final List<String> arguments =
                new ArrayList<>(List.of("exec", "--user", named ? user : ROOT_USER));
        arguments.addAll(options);
        if (!named && !ROOT_USER.equals(user)) {
            arguments.addAll(AsUser.NOTHING_OF_THE_TASKS);
        }
        arguments.add(container);
        arguments.addAll(named ? command : AsUser.of(user, command));
        return arguments;
    }

    /**
     * Returns an agent's or a session's command as it is started in the container, so that it and
     * all it starts have {@link #TASK_OOM_SCORE}.
     *
     * @param environment Names of the variables the exec is given; with one the shell would drop,
     *     the command starts without it and keeps its caller's score.
     * @param command Program and arguments, handed on byte for byte.
     * @return The command, through a shell that becomes it.
     */
    static List<String> firstToGo(
            final Collection<String> environment, final List<String> command) {
        if (!environment.stream().allMatch(SHELL_NAME.asMatchPredicate())) {
            return List.copyOf(command);
        }
        final List<String> wrapped = new ArrayList<>(List.of("sh", "-c", FIRST_TO_GO, "sh"));
        wrapped.addAll(command);
        return List.copyOf(wrapped);
    }

    /**
     * Constructor using the {@code podman} on the path.
     *
     * @param runner Runs the commands.
     */
    public Podman(CommandRunner runner) {
        this(runner, "podman");
    }

    /**
     * Constructor with an explicit executable.
     *
     * @param runner Runs the commands.
     * @param executable Program name or path.
     */
    public Podman(CommandRunner runner, String executable) {
        this(runner, executable, null);
    }

    /**
     * Constructor with the network configuration Porelo's own containers are started with.
     *
     * @param runner Runs the commands.
     * @param executable Program name or path.
     * @param networkConfiguration File {@link LoopbackMapping} is written to, or {@code null} to
     *     start containers with podman's configuration untouched.
     */
    public Podman(CommandRunner runner, String executable, @Nullable Path networkConfiguration) {
        this(runner, executable, networkConfiguration, System::getenv);
    }

    /**
     * Constructor with the environment to read the operator's terminal from.
     *
     * @param runner Runs the commands.
     * @param executable Program name or path.
     * @param networkConfiguration File {@link LoopbackMapping} is written to, or {@code null}.
     * @param environment Reads an environment variable, for a test that has its own.
     */
    public Podman(
            CommandRunner runner,
            String executable,
            @Nullable Path networkConfiguration,
            java.util.function.UnaryOperator<String> environment) {
        this(
                new PodmanSettings(
                        runner,
                        executable,
                        networkConfiguration,
                        environment,
                        null,
                        null,
                        () -> org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        PodmanSettings.PROCESS_TABLE,
                        new ExecWays()));
    }

    /**
     * Constructor with the settings every class that acts for this runtime shares.
     *
     * @param settings The settings.
     */
    Podman(final PodmanSettings settings) {
        this.settings = settings;
        this.limits = settings.limits();
        this.runner = settings.runner();
        this.executable = settings.executable();
        this.networkConfiguration = settings.networkConfiguration();
    }

    /** What this runtime is made with, shared by every class that acts for it. */
    private final PodmanSettings settings;

    /**
     * Returns the task containers as this runtime lists them, built from its own settings.
     *
     * @return The task containers.
     */
    @Override
    public org.fuin.porelo.runtime.container.TaskContainers containers() {
        return new PodmanContainers(settings);
    }

    /**
     * Returns the restarts of a task's stopped container, built from this runtime's settings: a
     * stopped podman container keeps its id and files, so podman has the role.
     *
     * @return The restarts.
     */
    @Override
    public Optional<org.fuin.porelo.runtime.container.TaskRestarts> restarts() {
        return Optional.of(new PodmanRestarts(settings));
    }

    /**
     * Returns the commands run in a task's container, built from this runtime's settings.
     *
     * @return The commands.
     */
    @Override
    public org.fuin.porelo.runtime.container.TaskCommands commands() {
        return new PodmanCommands(settings);
    }

    /**
     * Returns the files of a task's container, built from this runtime's settings.
     *
     * @return The files.
     */
    @Override
    public org.fuin.porelo.runtime.container.TaskFiles files() {
        return new PodmanFiles(settings);
    }

    /**
     * Returns the agent's sessions, built from this runtime's settings.
     *
     * @return The sessions.
     */
    @Override
    public org.fuin.porelo.runtime.container.TaskSessions sessions() {
        return new PodmanSessions(settings);
    }

    /**
     * Returns a task's images, built from this runtime's settings: podman builds and holds them.
     *
     * @return The images.
     */
    @Override
    public Optional<org.fuin.porelo.runtime.container.TaskImages> images() {
        return Optional.of(new PodmanImages(settings));
    }

    /**
     * Returns what this runtime is and gives.
     *
     * @return The facts.
     */
    @Override
    public org.fuin.porelo.runtime.container.RuntimeFacts facts() {
        return new PodmanFacts(settings);
    }

    /**
     * Returns a task's processes as this runtime tells them.
     *
     * @return The processes: podman's tasks run on this machine.
     */
    @Override
    public Optional<org.fuin.porelo.runtime.container.TaskProcesses> processes() {
        return Optional.of(this);
    }

    /**
     * Returns what this runtime needs of this machine and tells about it: podman runs here.
     *
     * @return The host.
     */
    @Override
    public Optional<org.fuin.porelo.runtime.container.RuntimeHost> host() {
        final Podman podman = this;
        return Optional.of(
                new org.fuin.porelo.runtime.container.RuntimeHost() {
                    @Override
                    public void startNamespace() {
                        podman.startNamespace();
                    }

                    @Override
                    public Optional<StalePause> stalePause() {
                        return podman.stalePause();
                    }

                    @Override
                    public Optional<String> hostAddress(final String image) {
                        return podman.hostAddressFromContainer(image);
                    }

                    @Override
                    public Optional<String> rootlessNetwork() {
                        return podman.rootlessNetworkCmd();
                    }

                    @Override
                    public Optional<java.nio.file.Path> layers() {
                        return podman.layers();
                    }

                    @Override
                    public Optional<java.nio.file.Path> running() {
                        return podman.folder("{{.Store.RunRoot}}");
                    }

                    @Override
                    public List<String> commandLine(final List<String> arguments) {
                        return podman.arguments(arguments);
                    }
                });
    }

    /**
     * Returns the probe that shows from inside a task that its network block holds, through this
     * runtime's one exec.
     *
     * @return The probe.
     */
    @Override
    public org.fuin.porelo.runtime.container.TaskNetwork network() {
        return NetworkProbe.of(settings);
    }

    /**
     * Builds the runtime a program hands its context: podman, with the settings every role shares.
     *
     * @param settings What every role acts with.
     * @return The runtime.
     */
    public static org.fuin.porelo.runtime.container.ContainerRuntime of(
            final org.fuin.porelo.runtime.container.RuntimeSettings settings) {
        final Podman podman =
                new Podman(
                                settings.runner(),
                                "podman",
                                settings.networkConfiguration(),
                                settings.environment())
                        .confining(settings.taskProfile())
                        .limitedBy(settings.limits())
                        .running(settings.ways());
        final var recorded = settings.recorded();
        return recorded == null ? podman : podman.recognizing(recorded);
    }

    /**
     * The factors this runtime's own time limits, and a task image's, follow; asked for only when a
     * limit is used, so a runtime made for something else never reads the account's settings.
     */
    private final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits;

    /** How long a container asked to stop has before podman kills it. */
    static final java.time.Duration STOP_GRACE = java.time.Duration.ofSeconds(5);

    /**
     * Returns this runtime with its time limits, and those a task image is built with, under the
     * account's factors.
     *
     * @param factors The factors.
     * @return The runtime.
     */
    public Podman limitedBy(final org.fuin.porelo.wire.LimitFactors factors) {
        return limitedBy(() -> factors);
    }

    /**
     * Returns this runtime with its time limits under factors asked for when a limit is used.
     *
     * @param factors Gives the factors.
     * @return The runtime.
     */
    public Podman limitedBy(
            final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> factors) {
        return new Podman(settings.withLimits(factors));
    }

    /**
     * Returns how long a container asked to stop has before podman kills it, in the whole seconds
     * {@code podman stop --time} takes, rounded up.
     *
     * @param limits The factors.
     * @return {@link #STOP_GRACE} under {@code machines}.
     */
    static long stopGrace(final org.fuin.porelo.wire.LimitFactors limits) {
        return (limits.machines(STOP_GRACE).toMillis() + 999) / 1000;
    }

    /**
     * Returns this runtime acting only on the tasks Porelo recorded, each by the container id it
     * recorded.
     *
     * <p><strong>A task is what Porelo made, never what is named like one</strong> (2026-10-04):
     * anything that runs as the account can start a container with any name and any label. So a
     * task is listed only when its live id is the one Porelo recorded when it created it, and every
     * act on a task - start, stop, remove, exec, its screen, a line typed into it - goes to that
     * id, never to the name. A name with no record is acted on by nothing.
     *
     * @param records Each task's name to the id recorded for it, or {@code null} for none.
     * @return The runtime that checks.
     */
    public Podman recognizing(java.util.function.Function<String, @Nullable String> records) {
        return new Podman(settings.withRecorded(records));
    }

    /**
     * Returns this runtime reading when a process started from the table given instead of the
     * host's: for a test, whose runner names processes the host does not have.
     *
     * @param table When the process of an id started, in clock ticks since the boot, or empty where
     *     there is none.
     * @return The runtime that reads it.
     */
    Podman startedBy(final java.util.function.LongFunction<Optional<Long>> table) {
        return new Podman(settings.withStarts(table));
    }

    /**
     * Returns this runtime running commands in a container the way given.
     *
     * @param ways The way of each container.
     * @return The runtime.
     */
    Podman running(final ExecWays ways) {
        return new Podman(settings.withWays(ways));
    }

    /**
     * Returns this runtime putting every start of the agent, or of what the agent controls, into an
     * AppArmor profile: the agent's unattended run, an attached shell and the task's session, whose
     * tmux server runs the agent. Porelo's own short execs - {@code infocmp}, {@code tee}, {@code
     * mkdir}, {@code chmod}, what runs as root - stay as they are.
     *
     * <p>Pass {@code AppArmorProfile.taskProfile()}: only a process wearing plain {@code porelo}
     * can serve the wrapped task's sockets. A stack such as {@code porelo//&unconfined} yields
     * {@code null}, leaving every start as it was.
     *
     * @param profile The profile, or {@code null} for none.
     * @return The runtime that puts the agent there.
     */
    public Podman confining(@Nullable String profile) {
        return new Podman(settings.withTaskProfile(profile));
    }

    /**
     * Returns a start of the agent as it is to be run in the container.
     *
     * @param container The container, by its name or id.
     * @param command Program and arguments.
     * @return The command, through {@link PodmanSessions#ENTER} where a task profile holds.
     */
    List<String> entering(String container, List<String> command) {
        return PodmanSessions.entering(
                GvisorContainer.taskProfile(settings, settings.target(container)), command);
    }

    /**
     * Returns what to hand podman for a container: for a task, the id Porelo recorded for it.
     *
     * @param container A container name.
     * @return The id recorded for a task; the name itself for anything else, or where nothing is
     *     recorded at all.
     * @throws NotATaskException For a task name Porelo has no record of.
     */
    String target(String container) {
        return settings.target(container);
    }

    private Command podman(String... arguments) {
        return settings.podman(arguments);
    }

    private Command podman(List<String> arguments) {
        return podman(arguments.toArray(String[]::new));
    }

    /**
     * Says how a podman call failed: its exit code and the first line it wrote to standard error.
     *
     * <p>That line is the one an operator can act on; a report that says only "failed" drops it.
     *
     * @param result The failed call.
     * @return For example {@code exit 125: Error: cannot set up namespace}.
     */
    private static String failure(CommandResult result) {
        final String first =
                result.standardError()
                        .lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .findFirst()
                        .orElse("");
        if (first.isEmpty()) {
            return "exit " + result.exitCode() + ", nothing on standard error";
        }
        return "exit "
                + result.exitCode()
                + ": "
                + (first.length() > 200 ? first.substring(0, 200) + "..." : first);
    }

    /**
     * Makes a call that lists and changes nothing in a scope of its own, where this machine can
     * give it one. A process's first podman call after a boot starts podman's pause process, which
     * stays in its starter's control group until that call ends; ended with that group, it leaves
     * every later call failing (see {@link StalePause}). Made before any other call of the process,
     * so none runs beside it.
     *
     * @throws CommandException If it fails, whether the scope or podman did.
     */
    public void startNamespace() {
        startNamespace(
                command ->
                        org.fuin.porelo.core.process.Scope.around(
                                "porelo podman namespace", command));
    }

    void startNamespace(final java.util.function.UnaryOperator<List<String>> scope) {
        listing(Command.of(scope.apply(podman("ps", "--quiet").arguments())));
    }

    /**
     * Asks podman for a listing and tells whether it fails because its pause process is gone.
     *
     * @return The file that names it, or empty for any other answer.
     */
    public Optional<StalePause> stalePause() {
        try {
            return stalePause(runner.run(podman("ps", "--quiet")));
        } catch (CommandException ex) {
            return Optional.empty();
        }
    }

    private Optional<StalePause> stalePause(final CommandResult result) {
        return settings.stalePause(result);
    }

    private CommandResult listing(final Command command) {
        return settings.listing(command);
    }

    /** Oldest podman Porelo runs on. */
    public static final int MINIMUM_MAJOR = 5;

    /**
     * Returns the podman version.
     *
     * @return Version string such as {@code 5.7.0}.
     */
    public String version() {
        return runner.runOrFail(podman("version", "--format", "{{.Client.Version}}"))
                .trimmedOutput();
    }

    /**
     * Tells whether this podman is one Porelo supports.
     *
     * <p>podman 4 is refused rather than run with less than the guarantees Porelo describes. It has
     * no pasta, so the host's loopback cannot be mapped into a container and a task could not reach
     * its git gate there. Ubuntu 24.04 LTS ships 4.9.3, so this is a real refusal and not a
     * theoretical one.
     *
     * @return Empty when the version is supported, otherwise what to say about it.
     */
    public Optional<String> unsupportedVersion() {
        final CommandResult result =
                runner.run(podman("version", "--format", "{{.Client.Version}}"));
        if (!result.successful()) {
            return Optional.of(
                    "podman fails 'podman version' ("
                            + failure(result)
                            + "); Porelo needs podman "
                            + MINIMUM_MAJOR
                            + " or newer");
        }
        final String reported = result.trimmedOutput();
        final int dot = reported.indexOf('.');
        try {
            if (Integer.parseInt(dot < 0 ? reported : reported.substring(0, dot))
                    >= MINIMUM_MAJOR) {
                return Optional.empty();
            }
        } catch (NumberFormatException ex) {
            // A version that cannot be read is not a version that can be trusted to be new enough,
            // and saying which one was found is what makes that reviewable.
            return Optional.of(
                    "podman reports '"
                            + reported
                            + "', which is not a version Porelo"
                            + " can read; it needs podman "
                            + MINIMUM_MAJOR
                            + " or newer");
        }
        return Optional.of(
                "podman "
                        + reported
                        + " is too old; Porelo needs podman "
                        + MINIMUM_MAJOR
                        + " or newer, because older ones cannot map this host's loopback"
                        + " into a container, and a task could not reach its git gate there");
    }

    /**
     * Returns the role that serves the containers a task's builds start.
     *
     * @return The role: podman runs them beside the task.
     */
    @Override
    public Optional<org.fuin.porelo.runtime.container.BuildContainers> buildContainers() {
        return Optional.of(new PodmanBuildContainers(settings));
    }

    /**
     * Returns the address a container reaches this host at.
     *
     * <p>Asked rather than assumed, because podman decides it: with pasta it is {@code
     * 169.254.1.2}, unless {@code containers.conf} names another, and without it the host's own LAN
     * address. A task whose rules open another address than it reaches could only show it as a push
     * that hangs.
     *
     * <p>It has to be a throwaway container rather than a query: the name is written into a
     * container's {@code /etc/hosts}, and podman fills that in only once the container starts -
     * after {@code create} there is not even a file. The image is one the caller already needs, so
     * nothing extra is pulled; one that is not there is loaded first, within its limit. It may be a
     * project's own and no hook of Porelo's need be there yet, so its entrypoint does not run, and
     * {@code cat} gets no capability and none of the account's proxy variables.
     *
     * @param image Image to ask with.
     * @return The address, or empty when it cannot be determined.
     */
    public Optional<String> hostAddressFromContainer(String image) {
        new PodmanImages(settings).load(image);
        final CommandResult result =
                runner.run(
                        podman(
                                "run",
                                "--rm",
                                "--entrypoint=",
                                "--http-proxy=false",
                                "--cap-drop=ALL",
                                "--security-opt=no-new-privileges",
                                image,
                                "cat",
                                "/etc/hosts"));
        if (!result.successful()) {
            return Optional.empty();
        }
        for (final String line : result.trimmedOutput().split("\n")) {
            final String entry = line.strip();
            if (entry.isEmpty() || entry.startsWith("#")) {
                continue;
            }
            final String[] fields = entry.split("\\s+");
            for (int i = 1; i < fields.length; i++) {
                if (ContainerDescription.HOST_FROM_CONTAINER.equals(fields[i])) {
                    return Optional.of(fields[0]);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Creates a container without starting it.
     *
     * @param specification What to create.
     * @return Container id.
     */
    public String create(ContainerDescription specification) {
        return containers().create(specification);
    }

    /**
     * Starts a created container, with Porelo's own network configuration.
     *
     * @param container Container name or id.
     */
    public void start(String container) {
        containers().start(container);
    }

    /**
     * Says whether podman gives its containers an SELinux label.
     *
     * @return {@code false} too where podman did not answer.
     */
    boolean selinuxLabels() {
        final CommandResult result =
                runner.run(podman("info", "--format", "{{.Host.Security.SELinuxEnabled}}"));
        return result.successful() && "true".equals(result.trimmedOutput());
    }

    /**
     * Returns how podman connects a rootless container to the network.
     *
     * <p>Asked rather than assumed, because it decides whether a task may start: {@link
     * LoopbackMapping} is a pasta option, and podman ignores it under slirp4netns without saying
     * so.
     *
     * @return {@code pasta} or {@code slirp4netns}, or empty when podman cannot be asked.
     */
    public Optional<String> rootlessNetworkCmd() {
        final CommandResult result =
                runner.run(podman("info", "--format", "{{.Host.RootlessNetworkCmd}}"));
        if (!result.successful() || result.trimmedOutput().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(result.trimmedOutput());
    }

    /**
     * Returns the folder podman keeps the layers of its images and containers in, as its storage
     * settings place it.
     *
     * @return The folder, or empty when podman cannot be asked or names none.
     */
    Optional<java.nio.file.Path> layers() {
        return folder("{{.Store.GraphRoot}}/{{.Store.GraphDriverName}}");
    }

    /** Returns a folder podman names of itself, or empty when it does not say one. */
    private Optional<java.nio.file.Path> folder(final String format) {
        final CommandResult result = runner.run(podman("info", "--format", format));
        final String said = result.trimmedOutput();
        return result.successful() && said.startsWith("/") && said.lines().count() == 1
                ? Optional.of(java.nio.file.Path.of(said))
                : Optional.empty();
    }

    /**
     * Returns how many paths the container has that its image does not.
     *
     * <p>What an agent installs inside a container - packages, a toolchain, a cache it warmed - is
     * destroyed with the container and has nowhere to arrive, unlike the workspace, which the gate
     * holds. Nothing else records it, so removal is the last moment it can be counted.
     *
     * <p>Added paths only. {@code podman diff} also reports a directory as changed the moment
     * anything under it moves, which is true of {@code /etc} and {@code /var} on any container that
     * ran at all, and counting those would put a number in front of an operator that is never zero
     * and therefore means nothing.
     *
     * @param container Container name or id.
     * @param without Paths that are not counted, with everything below them.
     * @return How many paths were added: zero for a container that is not there, empty when podman
     *     cannot say.
     */
    @Override
    public java.util.OptionalLong addedPaths(
            final String container, final java.util.List<String> without) {
        final CommandResult result;
        try {
            result = runner.run(podman("diff", target(container)));
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            return java.util.OptionalLong.empty();
        }
        if (!result.successful()) {
            // A container that is already gone added nothing that is still there; any other
            // failure is a number nobody knows, never a zero.
            return result.standardError().contains("no such container")
                    ? java.util.OptionalLong.of(0)
                    : java.util.OptionalLong.empty();
        }
        return java.util.OptionalLong.of(
                result.standardOutput()
                        .lines()
                        .filter(line -> line.startsWith("A "))
                        .map(line -> line.substring(2))
                        .filter(
                                path ->
                                        without.stream()
                                                .noneMatch(
                                                        each ->
                                                                path.equals(each)
                                                                        || path.startsWith(
                                                                                each + "/")))
                        .count());
    }

    @Override
    public Optional<Boolean> endedForMemory(final String container) {
        final CommandResult result;
        try {
            result =
                    runner.run(
                            podman(
                                    "inspect",
                                    "--format",
                                    "{{.State.OOMKilled}}",
                                    target(container)));
        } catch (final org.fuin.porelo.core.process.CommandException | NotATaskException ex) {
            return Optional.empty();
        }
        return switch (result.successful() ? result.trimmedOutput() : "") {
            case "true" -> Optional.of(Boolean.TRUE);
            case "false" -> Optional.of(Boolean.FALSE);
            default -> Optional.empty();
        };
    }

    /**
     * Returns the id of a container, if the runtime confirms it exists.
     *
     * @param container Container name.
     * @return Container id, or empty only for confirmed absence or a task name without a record.
     * @throws RuntimeUnreachable If the runtime cannot be asked or its answer gives no id.
     */
    public Optional<String> idOf(String container) {
        return containers().idOf(container);
    }

    /**
     * Inspects the captured container id directly, independently of its current name.
     *
     * @param id The recorded container id.
     * @return Absence or a terminal state only when positively confirmed.
     */
    public ContainerState stateOf(String id) {
        return containers().stateOf(id);
    }

    /**
     * Lists all identities in runtime order, failing if the inventory cannot be read.
     *
     * @return Full ids and states from one query.
     */
    public List<IdentityState> containerStates() {
        return containers().containerStates();
    }

    /**
     * Returns the init process of the run a mark of this runtime names, read from the mark itself:
     * whether that run still goes on is asked of {@link #containers()}.
     *
     * @param mark A mark {@code markOf} gave.
     * @return The process, or empty for a mark of another runtime.
     */
    @Override
    public Optional<org.fuin.porelo.runtime.container.TaskPid> processOf(
            final org.fuin.porelo.runtime.container.RunMark mark) {
        return PodmanContainers.processOf(mark);
    }

    /**
     * Lists the processes running in a container, each by the words of its command line, as the
     * host's process table shows them: nothing runs inside the container, whose image carries no
     * {@code ps}. Only a gVisor container is asked inside, since its own kernel alone knows them.
     *
     * @param container Container name or id.
     * @return The words of each process, or empty when the runtime did not say: a container that is
     *     not running, or an answer that is not the table asked for.
     */
    @Override
    public Optional<List<List<String>>> processes(String container) {
        final CommandResult result;
        try {
            result = runner.run(podman("top", target(container), "args"));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (!result.successful()) {
            return Optional.empty();
        }
        final List<String> lines = result.standardOutput().lines().toList();
        // The table's heading is how an answer is told from one that is no table at all.
        if (lines.isEmpty() || !lines.getFirst().strip().equals("COMMAND")) {
            return Optional.empty();
        }
        final List<List<String>> processes = new ArrayList<>();
        for (final String line : lines.subList(1, lines.size())) {
            if (!line.isBlank()) {
                processes.add(List.of(line.strip().split("\\s+")));
            }
        }
        // A running container has a first process, so a table without a row says nothing of what
        // runs inside. That is what podman answers under gVisor, whose processes the host's
        // process table does not hold.
        return processes.isEmpty()
                ? processesInside(container)
                : Optional.of(List.copyOf(processes));
    }

    /** Prints the command line of each process, a line break before each and a NUL after a word. */
    private static final String COMMAND_LINES =
            "for f in /proc/[0-9]*/cmdline; do echo; cat \"$f\" 2>/dev/null; done";

    /** The processes of a gVisor container as its own kernel names them, asked as its root. */
    private Optional<List<List<String>>> processesInside(final String container) {
        final CommandResult result;
        try {
            if (GvisorContainer.recorded(settings, target(container)).isEmpty()) {
                return Optional.empty();
            }
            result =
                    runner.run(
                            podman(
                                    settings.exec(
                                            ROOT_USER,
                                            List.of(),
                                            target(container),
                                            List.of("/bin/sh", "-c", COMMAND_LINES))));
        } catch (final RuntimeException ex) {
            return Optional.empty();
        }
        if (!result.successful() || result.standardOutputCut()) {
            return Optional.empty();
        }
        final List<List<String>> processes =
                result.standardOutput()
                        .lines()
                        .map(line -> List.of(line.split("\0")))
                        .filter(words -> !words.getFirst().isBlank())
                        .toList();
        return processes.isEmpty() ? Optional.empty() : Optional.of(processes);
    }

    /**
     * Stops a container without removing it.
     *
     * @param container Container name or id.
     * @return Whether podman said it stopped.
     */
    public boolean stop(String container) {
        return containers().stop(container);
    }

    /**
     * Stops a container, then removes it.
     *
     * @param container Container name or id.
     * @return Why the runtime refused the removal, or {@code null}.
     */
    public @Nullable String remove(String container) {
        return containers().remove(container);
    }

    /**
     * Removes a container, running or not, without stopping it first.
     *
     * @param container Container name or id.
     * @return Why the runtime refused, or {@code null}.
     */
    public @Nullable String forceRemove(String container) {
        return containers().forceRemove(container);
    }

    /**
     * Lists the names of all containers Porelo created.
     *
     * @return Container names, running or not.
     */
    public List<String> poreloContainers() {
        return containers().poreloContainers();
    }

    /**
     * Lists the login containers on this machine, running or not, each with the value of one label.
     *
     * @param label The label naming whose login it is.
     * @return Each login container's name with that label's value, "" where it carries none.
     */
    public java.util.Map<String, String> loginContainers(final String label) {
        return containers().loginContainers(label);
    }

    /**
     * Lists Porelo's containers with the state the runtime reports for each.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    public List<ContainerSummary> poreloTasks() {
        return containers().poreloTasks();
    }

    /**
     * Lists the containers shaped like a task, including ones whose recorded id no longer matches.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    public List<ContainerSummary> taskCandidates() {
        return containers().taskCandidates();
    }

    /**
     * Returns an argument list for the runtime, for a caller that runs it on this terminal.
     *
     * <p>Exists because an interactive login has to reach the person's own terminal: a command
     * whose output this collected would show them nothing, and a login that prints a URL nobody
     * sees is a login that never finishes.
     *
     * @param arguments What to pass to the runtime.
     * @return The executable followed by those arguments.
     */
    public List<String> arguments(List<String> arguments) {
        final List<String> all = new ArrayList<>();
        all.add(executable);
        all.addAll(arguments);
        return List.copyOf(all);
    }

    /** How long reading a task's file may take; a FIFO swapped in waits for a writer. */
    static final java.time.Duration READ_TIMEOUT = java.time.Duration.ofSeconds(60);
}
