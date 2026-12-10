package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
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
 */
record PodmanSettings(
        CommandRunner runner,
        String executable,
        @Nullable Path networkConfiguration,
        UnaryOperator<String> environment,
        @Nullable Function<String, @Nullable String> recorded,
        @Nullable String taskProfile,
        Supplier<LimitFactors> limits) {

    PodmanSettings withLimits(final Supplier<LimitFactors> factors) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                recorded,
                taskProfile,
                factors);
    }

    PodmanSettings withRecorded(final Function<String, @Nullable String> records) {
        return new PodmanSettings(
                runner,
                executable,
                networkConfiguration,
                environment,
                records,
                taskProfile,
                limits);
    }

    PodmanSettings withTaskProfile(final @Nullable String profile) {
        return new PodmanSettings(
                runner, executable, networkConfiguration, environment, recorded, profile, limits);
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
}
