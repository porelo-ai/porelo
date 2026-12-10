package org.fuin.porelo.runtime;

import java.util.List;
import org.fuin.porelo.runtime.container.Screen;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.container.Terminal;
import org.jspecify.annotations.Nullable;

/** The agent's session in a task, through podman and Porelo's tmux server. */
final class PodmanSessions implements TaskSessions {

    private final Podman podman;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanSessions(final PodmanSettings settings) {
        this.podman = new Podman(settings);
    }

    @Override
    public Terminal open(
            final String container, final @Nullable String script, final List<String> environment) {
        return Terminal.of(podman.sessionArguments(container, script, environment));
    }

    @Override
    public SessionState state(final String container) {
        return podman.sessionState(container);
    }

    @Override
    public boolean ended(final String container) {
        return podman.sessionEnded(container);
    }

    @Override
    public Screen screen(final String container, final int last, final boolean escapes) {
        return podman.screen(container, last, escapes);
    }

    @Override
    public boolean type(final String container, final String line) {
        return podman.type(container, line);
    }

    @Override
    public boolean enter(final String container) {
        return podman.enter(container);
    }

    @Override
    public Terminal attach(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label,
            final List<String> environment) {
        return Terminal.of(podman.attachArguments(container, shell, command, label, environment));
    }

    @Override
    public Terminal attach(
            final String container, final List<String> command, final List<String> environment) {
        return Terminal.of(podman.attachArguments(container, command, environment));
    }
}
