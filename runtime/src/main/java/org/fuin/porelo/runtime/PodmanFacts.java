package org.fuin.porelo.runtime;

import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.RuntimeFacts;

/**
 * What podman on this machine is and gives.
 *
 * <p>A stopped container keeps its filesystem until it is removed, so the work of a task is kept
 * over a stop. Beside that, every task container is created as {@link PodmanArguments} spells it,
 * with what is not yet a {@link Guarantee} of its own:
 *
 * <ul>
 *   <li>no new privileges
 *   <li>every capability dropped but SETUID and SETGID
 *   <li>a private network namespace
 *   <li>an init process that reaps
 *   <li>memory, processor and process limits
 * </ul>
 */
final class PodmanFacts implements RuntimeFacts {

    /** The promises Porelo asks of a runtime that podman keeps. */
    private static final Set<Guarantee> GUARANTEES = Set.of(Guarantee.KEEPS_WORK_OVER_STOP);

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
    public Set<Guarantee> guarantees() {
        return GUARANTEES;
    }

    @Override
    public Optional<String> unsupported() {
        return podman.unsupportedVersion();
    }
}
