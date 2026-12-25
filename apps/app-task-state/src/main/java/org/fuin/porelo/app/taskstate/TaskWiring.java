package org.fuin.porelo.app.taskstate;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.shield.HostEndpoint;
import org.jspecify.annotations.Nullable;

/**
 * The host-side endpoints one task container is wired to.
 *
 * <p>Grouped rather than passed as more arguments, because they share a property that is easy to
 * lose track of: each is decided <em>before</em> the container is created, since the firewall
 * ruleset has to name the gate's port and the mailbox has to exist before it can be mounted.
 *
 * @param gateAddress Address the git gate listens on, or {@code null} when the task has no
 *     workspace.
 * @param gatePort Port the git gate listens on, or zero.
 * @param brokerPort Port the task's credential broker listens on, or zero where nothing is
 *     brokered.
 * @param repositoryPort Port the task's package repository broker listens on, or zero where it
 *     serves none.
 * @param mailbox Host path of the half of the task's mailbox that is mounted, or {@code null} when
 *     the task exchanges no messages. Never the mailbox's root: what the host keeps - the refused
 *     originals above all - stays outside the mount.
 * @param services Where the task reaches its resolver and its proxy on this host.
 */
public record TaskWiring(
        @Nullable String gateAddress,
        int gatePort,
        int brokerPort,
        int repositoryPort,
        @Nullable Path mailbox,
        List<HostEndpoint> services) {

    /** Copies the list. */
    public TaskWiring {
        services = List.copyOf(services);
    }

    /**
     * Constructor for a task without a broker, whose resolver and proxy are not up yet.
     *
     * @param gateAddress Address the git gate listens on, or {@code null}.
     * @param gatePort Port the git gate listens on, or zero.
     * @param mailbox Host path of the mounted half of the mailbox, or {@code null}.
     */
    public TaskWiring(
            final @Nullable String gateAddress, final int gatePort, final @Nullable Path mailbox) {
        this(gateAddress, gatePort, 0, 0, mailbox, List.of());
    }

    /** Where every helper that serves a task listens on this host. */
    public static final String LOOPBACK = "127.0.0.1";

    /**
     * Returns the base URL a task reaches its credential broker at: this host by the name every
     * container has for it in its {@code /etc/hosts}, so no resolver is asked, and the port held
     * for the task's broker.
     *
     * @param port The broker's port on this host's loopback.
     * @return The URL, without a path.
     */
    public static String brokerUrl(final int port) {
        return "http://"
                + org.fuin.porelo.runtime.ContainerDescription.HOST_FROM_CONTAINER
                + ":"
                + port;
    }

    /**
     * Returns the address a task reads a repository with a credential at, through its broker.
     *
     * @param port The repository broker's port on this host's loopback.
     * @param token The task's token, the first part of the path. The address is worth what it is.
     * @param name The repository's name.
     * @return {@code http://host.containers.internal:<port>/<token>/<name>/}.
     */
    public static String repositoryUrl(final int port, final String token, final String name) {
        return brokerUrl(port) + "/" + token + "/" + name + "/";
    }

    /**
     * Returns wiring for a task with nothing attached.
     *
     * @return Empty wiring.
     */
    public static TaskWiring none() {
        return new TaskWiring(null, 0, null);
    }

    /**
     * Returns a copy with the mounted half of the mailbox set.
     *
     * @param box Host path of the directory holding the agent's inbox, outbox and sent copies.
     * @return New wiring.
     */
    public TaskWiring withMailbox(Path box) {
        return new TaskWiring(gateAddress, gatePort, brokerPort, repositoryPort, box, services);
    }

    /**
     * Returns a copy with the task's network services up.
     *
     * @param endpoints Where the task reaches them on this host.
     * @return New wiring.
     */
    public TaskWiring withServices(final List<HostEndpoint> endpoints) {
        return new TaskWiring(
                gateAddress, gatePort, brokerPort, repositoryPort, mailbox, endpoints);
    }
}
