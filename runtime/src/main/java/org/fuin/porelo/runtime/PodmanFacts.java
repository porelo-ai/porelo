package org.fuin.porelo.runtime;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.RuntimeFacts;

/**
 * What podman on this machine is and gives.
 *
 * <p>Its answer covers the containers created from a {@link ContainerDescription}: the tasks and
 * the container of the network block's proof. {@link PodmanArguments#create} gives each of them
 * every {@link Guarantee}:
 *
 * <ul>
 *   <li>its work kept over a stop: a stopped container keeps its filesystem until it is removed
 *   <li>no new privileges
 *   <li>every capability dropped but SETUID, SETGID and NET_BIND_SERVICE
 *   <li>a private network namespace
 *   <li>an init process that reaps
 *   <li>a memory and a processor limit where the description has one, and always a process limit
 * </ul>
 *
 * <p>The login container is started with arguments of its own, on the host's network and without
 * these protections; it is no task, and this answer does not cover it.
 */
final class PodmanFacts implements RuntimeFacts {

    /** The promises Porelo asks of a runtime that podman keeps. */
    private static final Set<Guarantee> GUARANTEES =
            Set.copyOf(
                    EnumSet.of(
                            Guarantee.KEEPS_WORK_OVER_STOP,
                            Guarantee.NO_NEW_PRIVILEGES,
                            Guarantee.CAPABILITIES_DROPPED,
                            Guarantee.PRIVATE_NETWORK,
                            Guarantee.REAPING_INIT,
                            Guarantee.MEMORY_LIMIT,
                            Guarantee.PROCESSOR_LIMIT,
                            Guarantee.PROCESS_LIMIT));

    /**
     * The system property that has podman share no folder, for an acceptance scenario: what a
     * runtime without shared folders needs is then proven with the podman of the machine.
     */
    static final String SHARES_NOTHING = "porelo.podman.shares-nothing";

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
    public boolean selinuxLabels() {
        return podman.selinuxLabels();
    }

    /** Podman mounts folders into its own containers and into gVisor's alike. */
    @Override
    public boolean sharesFolders(final TaskRuntime runtime) {
        return !Boolean.getBoolean(SHARES_NOTHING);
    }

    @Override
    public Optional<String> unsupported() {
        return podman.unsupportedVersion();
    }
}
