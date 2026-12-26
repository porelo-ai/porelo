package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProgramSpan;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.runtime.container.ExecWay;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * What one podman runtime is made with, shared by {@link Podman} and every class that acts for it,
 * so each is built from the same runner, executable, network configuration, environment,
 * recognizing function, task profile and factors.
 *
 * @param runner Runs the commands.
 * @param executable Program name or path.
 * @param networkConfiguration File {@link LoopbackMapping} is written to, or {@code null}.
 * @param environment Reads an environment variable.
 * @param recorded Each task's name to the container id Porelo recorded when it made it, or {@code
 *     null}; absent, nothing is checked.
 * @param taskProfile The AppArmor profile an agent's start enters, or {@code null}.
 * @param limits The factors the time limits follow, asked for only when a limit is used.
 * @param starts When the host's process of an id started, as its process table says; empty where
 *     there is no such process or its start cannot be read.
 * @param ways How a command is run in a container.
 */
record PodmanSettings(
        CommandRunner runner,
        String executable,
        @Nullable Path networkConfiguration,
        UnaryOperator<String> environment,
        @Nullable Function<String, @Nullable String> recorded,
        @Nullable String taskProfile,
        Supplier<LimitFactors> limits,
        LongFunction<Optional<Long>> starts,
        ExecWays ways) {

    /** Settings that know of no container yet how a command is run in it. */
    PodmanSettings(
            final CommandRunner runner,
            final String executable,
            final @Nullable Path networkConfiguration,
            final UnaryOperator<@Nullable String> environment,
            final @Nullable Function<String, @Nullable String> recorded,
            final @Nullable String taskProfile,
            final Supplier<LimitFactors> limits,
            final LongFunction<Optional<Long>> starts) {
        this(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                taskProfile,
                limits,
                starts,
                new ExecWays());
    }

    /** The host's own process table. */
    static final LongFunction<Optional<Long>> PROCESS_TABLE =
            org.fuin.porelo.wire.ProcessStart::ticks;

    PodmanSettings withStarts(final LongFunction<Optional<Long>> table) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                taskProfile,
                limits,
                table,
                ways);
    }

    PodmanSettings withLimits(final Supplier<LimitFactors> factors) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                taskProfile,
                factors,
                starts,
                ways);
    }

    PodmanSettings withRecorded(final Function<String, @Nullable String> records) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                records,
                taskProfile,
                limits,
                starts,
                ways);
    }

    PodmanSettings withTaskProfile(final @Nullable String profile) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                profile,
                limits,
                starts,
                ways);
    }

    PodmanSettings withWays(final ExecWays chosen) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                taskProfile,
                limits,
                starts,
                chosen);
    }

    /**
     * Returns the start of a command in a container, its user always named.
     *
     * <p>Where podman does not say what the container was made for, no way is guessed. Root's
     * command is the same either way and starts as ever, so podman's own refusal is what its caller
     * reads. In place of the agent's comes an exec that says why and ends with 125, as podman's
     * refusal does; a container that is gone refuses it in podman's own words.
     *
     * @param user {@link Podman#AGENT_USER} or {@link Podman#ROOT_USER}.
     * @param options Options of the exec.
     * @param container The container, as {@link #target} gave it.
     * @param command The program and its arguments.
     * @return The arguments, without the executable.
     * @throws ContainerException Where the container's runtime starts no command.
     */
    List<String> exec(
            final String user,
            final List<String> options,
            final String container,
            final List<String> command) {
        final ExecWay way;
        try {
            way = ways.of(container, () -> GvisorContainer.madeFor(this, container));
        } catch (GvisorContainer.Unnamed | CommandException ex) {
            final boolean root = Podman.ROOT_USER.equals(user);
            return Podman.exec(
                    ExecWay.NAMES_USERS,
                    Podman.ROOT_USER,
                    root ? options : List.of(),
                    container,
                    root
                            ? command
                            : List.of(
                                    "/bin/sh",
                                    "-c",
                                    "echo \"porelo: $1\" >&2; exit 125",
                                    "sh",
                                    "nothing was started: " + ex.getMessage()));
        }
        return Podman.exec(way, user, options, container, command);
    }

    /**
     * Returns what to hand podman for a container: for a task, the id Porelo recorded for it.
     *
     * @param container A container name.
     * @return The id recorded for a task; the name itself for anything else, or where nothing is
     *     recorded at all.
     * @throws NotATaskException For a task name Porelo has no record of.
     */
    String target(final String container) {
        if (recorded == null || !ContainerName.isTask(container)) {
            return container;
        }
        final String id = recorded.apply(container);
        if (id == null || id.isBlank()) {
            throw new NotATaskException(container);
        }
        return id;
    }

    /**
     * Tells whether a listed task is one Porelo recorded, by its live id.
     *
     * @param summary A listed container.
     * @return {@code true} where nothing is recorded at all, or its id is the one recorded.
     */
    boolean recognized(final ContainerSummary summary) {
        return recorded == null
                || summary.id() != null && summary.id().equals(recorded.apply(summary.name()));
    }

    Command podman(final String... arguments) {
        final List<String> all = new ArrayList<>();
        all.add(executable);
        all.addAll(List.of(arguments));
        return Command.of(all);
    }

    /**
     * Runs a listing, saying where it fails because podman's pause process is gone.
     *
     * @param command The listing.
     * @return Its result, successful.
     * @throws CommandException If it fails.
     */
    CommandResult listing(final Command command) {
        final CommandResult result = runner.run(command);
        final Optional<StalePause> stale = stalePause(result);
        if (stale.isEmpty()) {
            return result.orFail();
        }
        throw new CommandException(
                command,
                new CommandResult(
                        command,
                        result.exitCode(),
                        result.standardOutput(),
                        result.standardError().strip()
                                + "\n"
                                + stale.get().problem()
                                + "; "
                                + stale.get().action()));
    }

    Optional<StalePause> stalePause(final CommandResult result) {
        if (result.successful()) {
            return Optional.empty();
        }
        final String runtime = environment.apply("XDG_RUNTIME_DIR");
        return StalePause.in(
                result.standardError(),
                runtime == null || runtime.isBlank()
                        ? "/run/user/" + org.fuin.porelo.core.process.SocketPeer.ownUid()
                        : runtime,
                Path.of("/proc"));
    }

    /**
     * Starts a runtime command as its own process, its output discarded, and waits for it. The
     * program a test names in {@link Podman#NAMED} is started in place of podman, so a unit test
     * never reaches the machine's own.
     *
     * @param arguments The command, the executable first.
     * @param input File whose bytes go to its standard input, or {@code null} for none.
     * @return Its exit code.
     * @throws ContainerException If it cannot be started or the wait is interrupted.
     */
    int started(final List<String> arguments, final @Nullable Path input) {
        return started(arguments, input, null);
    }

    /** As the other, ending the program and throwing where it outlasts a limit given. */
    int started(
            final List<String> arguments,
            final @Nullable Path input,
            final @Nullable Duration limit) {
        final List<String> started = new ArrayList<>(arguments);
        final String named = System.getProperty(Podman.NAMED);
        if (named != null && !named.isBlank()) {
            started.set(0, named);
        }
        final ProcessBuilder builder = new ProcessBuilder(started);
        if (input != null) {
            builder.redirectInput(input.toFile());
        }
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        try {
            return ProgramSpan.around(
                    arguments,
                    null,
                    span -> {
                        final Process process = builder.start();
                        if (limit == null) {
                            return process.waitFor();
                        }
                        if (!process.waitFor(limit)) {
                            process.destroyForcibly();
                            span.failed("TimedOut");
                            throw new RunTimedOut(limit);
                        }
                        return process.exitValue();
                    });
        } catch (java.io.IOException ex) {
            throw new ContainerException("Cannot start " + started.getFirst(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ContainerException("Interrupted while waiting for " + started.getFirst(), ex);
        }
    }
}
