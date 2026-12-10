package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.RunClient;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.jspecify.annotations.Nullable;

/** Runs commands in a task's container through podman, built from its runtime's settings. */
final class PodmanCommands implements TaskCommands {

    private final PodmanSettings settings;

    private final Podman podman;

    /**
     * Constructor with the settings of the runtime it runs for.
     *
     * @param settings The runtime's settings.
     */
    PodmanCommands(final PodmanSettings settings) {
        this.settings = settings;
        this.podman = new Podman(settings);
    }

    @Override
    public CommandResult ask(
            final String container,
            final Map<String, String> environment,
            final List<String> command) {
        return podman.ask(container, environment, command);
    }

    @Override
    public int asRoot(
            final String container, final List<String> command, final @Nullable Path input) {
        return settings.started(
                input == null
                        ? podman.asRootArguments(container, command)
                        : podman.asRootWithInputArguments(container, command),
                input);
    }

    @Override
    public CommandResult askAsRoot(final String container, final List<String> command) {
        return settings.runner().run(Command.of(podman.asRootArguments(container, command)));
    }

    @Override
    public int asRootDetached(final String container, final List<String> command) {
        return settings.started(podman.asRootDetachedArguments(container, command), null);
    }

    @Override
    public int asUserDetached(
            final String container, final String user, final List<String> command) {
        return settings.started(podman.asUserDetachedArguments(container, user, command), null);
    }

    @Override
    public int execute(
            final String container,
            final Map<String, String> environment,
            final List<String> command,
            final Path output,
            final Duration timeout,
            final @Nullable RunClient client) {
        return podman.execute(container, environment, command, output, timeout, client);
    }

    @Override
    public PinnedBinary.Answer pinnedBinary(final String container, final String name) {
        return podman.pinnedBinary(container, name);
    }
}
