package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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
 */
record PodmanSettings(
        CommandRunner runner,
        String executable,
        @Nullable Path networkConfiguration,
        UnaryOperator<String> environment,
        @Nullable Function<String, @Nullable String> recorded,
        @Nullable String taskProfile,
        Supplier<LimitFactors> limits,
        LongFunction<Optional<Instant>> starts) {

    /** The host's own process table. */
    static final LongFunction<Optional<Instant>> PROCESS_TABLE =
            pid -> ProcessHandle.of(pid).flatMap(handle -> handle.info().startInstant());

    PodmanSettings withStarts(final LongFunction<Optional<Instant>> table) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                taskProfile,
                limits,
                table);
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
                starts);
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
                starts);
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
                starts);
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
