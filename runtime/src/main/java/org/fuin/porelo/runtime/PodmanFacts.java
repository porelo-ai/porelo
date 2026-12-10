package org.fuin.porelo.runtime;

import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.container.RuntimeFacts;

/** What podman on this machine is and gives. */
final class PodmanFacts implements RuntimeFacts {

    /** What every task container is created with, as {@link PodmanArguments} spells it. */
    private static final List<String> GUARANTEES =
            List.of(
                    "no new privileges",
                    "every capability dropped but SETUID and SETGID",
                    "a private network namespace",
                    "an init process that reaps",
                    "memory, processor and process limits");

    private final Podman podman;

    /**
     * Constructor with the settings of the runtime it describes.
     *
     * @param settings The runtime's settings.
     */
    PodmanFacts(final PodmanSettings settings) {
        this.podman = new Podman(settings);
    }

    @Override
    public String kind() {
        return "podman";
    }

    @Override
    public String version() {
        return podman.version();
    }

    @Override
    public List<String> guarantees() {
        return GUARANTEES;
    }

    @Override
    public Optional<String> unsupported() {
        return podman.unsupportedVersion();
    }
}
