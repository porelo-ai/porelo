package org.fuin.porelo.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProgramSpan;
import org.fuin.porelo.runtime.container.CommandOutcome;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunClient;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.jspecify.annotations.Nullable;

/**
 * Runs commands in a task's container through podman, built from its runtime's settings. Every exec
 * names the user it runs as, through {@link Podman#exec}.
 */
final class PodmanCommands implements TaskCommands {

    private final PodmanSettings settings;

    /** Wraps an agent's start into the task profile, as it does the sessions' starts. */
    private final Podman podman;

    /** Tells whether a task goes on, where a command's code leaves it open. */
    private final PodmanContainers containers;

    /**
     * Constructor with the settings of the runtime it runs for.
     *
     * @param settings The runtime's settings.
     */
    PodmanCommands(final PodmanSettings settings) {
        this.settings = settings;
        this.podman = new Podman(settings);
        this.containers = new PodmanContainers(settings);
    }

    /**
     * Runs a short command in a container and returns what it printed.
     *
     * <p>For the small questions - what does the workspace look like, what is this variable set to
     * - where the answer is the point and it fits in memory. {@link #execute} is for an agent run,
     * whose output is measured in megabytes and belongs in a file.
     *
     * <p><strong>Execs as the container's agent user, never as its root.</strong> Porelo runs git
     * in the workspace the agent writes through this and {@link #execute}, so a hook, filter,
     * fsmonitor, {@code sshCommand}, credential helper or {@code insteadOf} the agent planted runs
     * with only the rights the agent already has: no capabilities, no new privileges. No exec as
     * the root runs git.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @return The result, successful or not.
     */
    @Override
    public CommandResult ask(
            final String container,
            final Map<String, String> environment,
            final List<String> command) {
        final List<String> arguments =
                settings.exec(
                        Podman.AGENT_USER,
                        PodmanArguments.passedThrough(environment.keySet()),
                        settings.target(container),
                        command);
        return settings.runner()
                .run(
                        settings.podman(arguments.toArray(String[]::new))
                                .withEnvironment(environment));
    }

    @Override
    public CommandResult askAsRun(
            final String container, final List<String> command, final Duration limit) {
        return settings.runner()
                .run(Command.of(executeArguments(container, Map.of(), command)).withTimeout(limit));
    }

    @Override
    public Process relay(
            final String container,
            final List<String> command,
            final ProcessBuilder.Redirect errors)
            throws IOException {
        return new ProcessBuilder(relayArguments(container, command)).redirectError(errors).start();
    }

    @Override
    public int asRoot(
            final String container, final List<String> command, final @Nullable Path input) {
        return settings.started(
                input == null
                        ? asRootArguments(container, command)
                        : asRootWithInputArguments(container, command),
                input);
    }

    @Override
    public CommandResult askAsRoot(final String container, final List<String> command) {
        return settings.runner().run(Command.of(asRootArguments(container, command)));
    }

    @Override
    public CommandResult askAsRoot(
            final String container, final List<String> command, final Duration limit) {
        return settings.runner()
                .run(Command.of(asRootArguments(container, command)).withTimeout(limit));
    }

    @Override
    public int asRootDetached(final String container, final List<String> command) {
        return settings.started(asRootDetachedArguments(container, command), null);
    }

    @Override
    public int asRootDetached(
            final String container, final List<String> command, final Duration limit) {
        return settings.started(asRootDetachedArguments(container, command), null, limit);
    }

    /**
     * Checks, as the container's root, the program the task's image pinned for a name.
     *
     * @param container Container name or id.
     * @param name The program's bare name, as the image recorded it.
     * @return Its checked path, or why it must not be started; a check that could not run is not an
     *     answer of yes.
     */
    @Override
    public PinnedBinary.Answer pinnedBinary(final String container, final String name) {
        if (!PinnedBinary.pinnable(name)) {
            return new PinnedBinary.Unpinned(PinnedBinary.Reason.UNRECORDED, name);
        }
        try {
            return PinnedBinary.read(
                    name,
                    settings.runner()
                            .run(
                                    settings.podman(
                                            settings.exec(
                                                            Podman.ROOT_USER,
                                                            List.of(),
                                                            settings.target(container),
                                                            List.of(
                                                                    "/bin/sh",
                                                                    "-c",
                                                                    PinnedBinary.CHECK,
                                                                    PinnedBinary.CHECKED_BY,
                                                                    name))
                                                    .toArray(String[]::new))));
        } catch (RuntimeException ex) {
            return new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, "");
        }
    }

    /**
     * Returns the argument list an unattended run is started with.
     *
     * <p>Separate so it can be read without starting anything, which is the only way to assert what
     * it does NOT contain.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @return Arguments.
     */
    List<String> executeArguments(
            final String container,
            final Map<String, String> environment,
            final List<String> command) {
        return runArguments(container, List.of(), environment, command);
    }

    /**
     * Returns the arguments of {@link #relay}: an agent run's, with standard input kept open.
     *
     * @param container Container name or id.
     * @param command Program and arguments.
     * @return Arguments.
     */
    List<String> relayArguments(final String container, final List<String> command) {
        return runArguments(container, List.of("--interactive"), Map.of(), command);
    }

    private List<String> runArguments(
            final String container,
            final List<String> first,
            final Map<String, String> environment,
            final List<String> command) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        final List<String> options = new ArrayList<>(first);
        options.addAll(PodmanArguments.passedThrough(environment.keySet()));
        options.addAll(Podman.NO_START_FILES);
        arguments.addAll(
                settings.exec(
                        Podman.AGENT_USER,
                        options,
                        settings.target(container),
                        Podman.firstToGo(
                                environment.keySet(), podman.entering(container, command))));
        return List.copyOf(arguments);
    }

    /**
     * Writes the exit code of the command it is given to the file it is named after, whole, and
     * ends with that code. It writes nothing beside it: its output is the run's log.
     */
    private static final String KEEPING_EXIT =
            "\"$@\"; code=$?;"
                    + " { printf '%s\\n' \"$code\" >\"$0.new\" && mv -f \"$0.new\" \"$0\"; } 2>/dev/null;"
                    + " exit \"$code\"";

    /**
     * Returns what starts a run's client: in a scope of its own, so that its starter's end does not
     * end it, and through a shell that keeps its exit code.
     *
     * @param container The task, which the scope is named after.
     * @param environment The run's variables; one the shell would drop has the client started
     *     without it, and its exit code is then not kept.
     * @param client What the client leaves.
     * @param arguments The client's own command.
     * @return The command.
     */
    static List<String> clientArguments(
            final String container,
            final Map<String, String> environment,
            final RunClient client,
            final List<String> arguments) {
        final List<String> kept = new ArrayList<>();
        if (environment.keySet().stream().allMatch(Podman.SHELL_NAME.asMatchPredicate())) {
            kept.addAll(List.of("/bin/sh", "-c", KEEPING_EXIT, client.exit().toString()));
        }
        kept.addAll(arguments);
        return org.fuin.porelo.core.process.Scope.around("porelo " + container + " run", kept);
    }

    /**
     * Runs a command inside a running container and writes its output to a file.
     *
     * <p>Output goes to a file rather than being collected in memory: an agent run produces a great
     * deal of it, and the file is also what the agent's own formatter is later asked to render.
     * Podman's own start rather than the runner's: it streams to the log and hands the client's
     * process out. The program a test names in {@link Podman#NAMED} is started in place of podman.
     *
     * @param container Container name or id.
     * @param environment Extra variables for this command only.
     * @param command Program and arguments.
     * @param output File to write standard output and error into.
     * @param timeout How long the command may run.
     * @param client What the client leaves, or {@code null} for one that is its starter's alone.
     * @return What became of the command.
     * @throws ContainerException If the command cannot be started.
     */
    @Override
    public CommandOutcome execute(
            final String container,
            final Map<String, String> environment,
            final List<String> command,
            final Path output,
            final Duration timeout,
            final @Nullable RunClient client) {

        // NO --interactive, and that is load-bearing rather than an omission. Measured on
        // 2026-09-12: two shipped agents block at startup when stdin is an open pipe - one sat in
        // 'readPipedInput' past 150 s, pi produced nothing for 180 s - and both run normally with
        // stdin closed. Without '-i' podman attaches nothing to the container's stdin, so the agent
        // sees it closed. Adding the flag here would hang an unattended run forever, and it would
        // look like a task that is WORKING, because the agent's own "still starting" lines keep the
        // log growing. A test asserts this flag stays absent.
        final List<String> arguments =
                new ArrayList<>(executeArguments(container, environment, command));
        final List<String> recorded = List.copyOf(arguments);
        final String named = System.getProperty(Podman.NAMED);
        if (named != null && !named.isBlank()) {
            arguments.set(0, named);
        }

        // Read before the command starts, so that a task started again meanwhile is not this one.
        final Supplier<RunAnswer> task =
                client == null ? () -> now(container) : sameRun(container, client);
        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    client == null
                                            ? arguments
                                            : clientArguments(
                                                    container, environment, client, arguments))
                            .redirectErrorStream(true)
                            .redirectOutput(output.toFile());
            // Where the values go, since the arguments above carry only the names.
            builder.environment().putAll(environment);
            final int code =
                    ProgramSpan.around(
                            recorded, container, span -> exited(builder, timeout, client, span));
            return client == null
                    ? CommandOutcome.of(code, task)
                    : CommandOutcome.ofRun(code, task, client.mayRun());
        } catch (IOException ex) {
            throw new ContainerException("Cannot run the agent in " + container, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ContainerException("Interrupted while running the agent", ex);
        }
    }

    /** Asks whether a task runs at all, for a command nothing was read of before. */
    private RunAnswer now(final String container) {
        try {
            return containers.markOf(container).isPresent() ? RunAnswer.RUNS : RunAnswer.ENDED;
        } catch (RuntimeUnreachable ex) {
            return RunAnswer.UNANSWERED;
        }
    }

    /** Asks whether the run of the task that goes on now is over. */
    private Supplier<RunAnswer> sameRun(final String container, final RunClient client) {
        final Optional<RunMark> mark;
        try {
            mark = containers.markOf(container);
        } catch (RuntimeUnreachable ex) {
            // Which run the command began in is not known, so no later answer is about it.
            return () -> RunAnswer.UNANSWERED;
        }
        return () -> {
            final RunAnswer answer =
                    mark.isEmpty() ? RunAnswer.ENDED : containers.ask(mark.orElseThrow());
            // Stopped and started between the mark and the command, the task holds it all the same.
            return answer == RunAnswer.ENDED
                            && now(container) != RunAnswer.ENDED
                            && client.mayRun().getAsBoolean()
                    ? RunAnswer.UNANSWERED
                    : answer;
        };
    }

    private static int exited(
            final ProcessBuilder builder,
            final Duration timeout,
            final @Nullable RunClient client,
            final ProgramSpan span)
            throws IOException, InterruptedException {
        final Process process = builder.start();
        if (client != null) {
            client.started().accept(process.toHandle());
        }
        if (!process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
            // Only the client: the agent in the container goes on until the caller stops it.
            // The shell goes first, so it keeps no exit code of a client ended here; what it
            // started would go on without it.
            final List<ProcessHandle> started = process.children().toList();
            process.destroyForcibly();
            started.forEach(ProcessHandle::destroyForcibly);
            span.failed("TimedOut");
            throw new RunTimedOut(timeout);
        }
        return process.exitValue();
    }

    /**
     * Returns the arguments that run a command as root in a task's container: what Porelo does with
     * the files it hands to a task, which the agent may read but not change.
     *
     * <p>The command and its arguments stay separate, never one string for a shell: a file name a
     * person chose must only ever be a path.
     *
     * @param container Container name.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    List<String> asRootArguments(final String container, final List<String> command) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(
                settings.exec(Podman.ROOT_USER, List.of(), settings.target(container), command));
        return arguments;
    }

    /**
     * Returns the arguments that start a command as root in a task's container and return at once,
     * the command going on in the container: a writer that lives as long as the container does.
     *
     * @param container Container name.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    List<String> asRootDetachedArguments(final String container, final List<String> command) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(
                settings.exec(
                        Podman.ROOT_USER,
                        List.of("--detach"),
                        settings.target(container),
                        command));
        return arguments;
    }

    /**
     * Returns the arguments that run a command as root in a task's container, reading standard
     * input.
     *
     * @param container Container name.
     * @param command The command and its arguments.
     * @return Arguments.
     */
    List<String> asRootWithInputArguments(final String container, final List<String> command) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        arguments.addAll(
                settings.exec(
                        Podman.ROOT_USER,
                        List.of("--interactive"),
                        settings.target(container),
                        command));
        return arguments;
    }
}
