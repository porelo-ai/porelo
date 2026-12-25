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
 * @param mailbox Host path of the half of the task's mailbox that is mounted, or {@code null} when
 *     the task exchanges no messages. Never the mailbox's root: what the host keeps - the refused
 *     originals above all - stays outside the mount.
 * @param services Where the task reaches its resolver and its proxy on this host.
 */
public record TaskWiring(
        @Nullable String gateAddress,
        int gatePort,
        @Nullable Path mailbox,
        List<HostEndpoint> services) {

    /** Copies the list. */
    public TaskWiring {
        services = List.copyOf(services);
    }

    /**
     * Constructor for a task whose resolver and proxy are not up yet.
     *
     * @param gateAddress Address the git gate listens on, or {@code null}.
     * @param gatePort Port the git gate listens on, or zero.
     * @param mailbox Host path of the mounted half of the mailbox, or {@code null}.
     */
    public TaskWiring(
            final @Nullable String gateAddress, final int gatePort, final @Nullable Path mailbox) {
        this(gateAddress, gatePort, mailbox, List.of());
    }

    /**
     * Where the vault socket is inside the container: bound there by the task's relay, never
     * mounted from the host, whose account could replace a mounted file. A directory of its own,
     * the task's root's alone, so the agent reaches the socket and cannot replace it.
     */
    public static final String VAULT_SOCKET = "/run/porelo-vault/vault.sock";

    /**
     * Base URL handed to an agent alongside {@link #VAULT_SOCKET}.
     *
     * <p>The socket carries the traffic, so the host and port here are never dialled - but the
     * variable still has to be set. Measured: with only the socket variable set, an agent falls
     * back to its own compiled-in endpoint and resolves the provider's own host 184 times in a
     * single run, which the firewall then drops. Setting a base URL is what stops it.
     *
     * <p>Loopback rather than a real name so that an agent which ignores the socket variable fails
     * closed against nothing listening, instead of reaching the provider.
     *
     * <p>A literal address rather than {@code localhost}: measured, a Node agent resolves that name
     * to {@code ::1} first and gets a connection refused, because the listener is on the IPv4
     * loopback. Depending on name resolution here is wrong anyway - the container's resolver
     * answers NXDOMAIN for everything that is not explicitly allowed.
     *
     * <p>The same address is where the proxy actually listens for an agent that declared it can
     * only address a URL - bound inside that container's own network namespace. One convention for
     * both: for a socket agent nothing answers here, and for a URL agent the broker does.
     */
    public static final String VAULT_URL = "http://127.0.0.1:9419";

    /** Port in {@link #VAULT_URL}, bound in the container's namespace for a URL agent. */
    public static final int VAULT_PORT = 9419;

    /**
     * The port the task's repository broker is relayed to in the task's own namespace. Not 9420,
     * which a sign-in's redirect takes on the host ({@code CodeGrant}).
     */
    public static final int REPOSITORY_PORT = 9421;

    /** Base URL of the task's repository broker; a repository is read under {@code /<name>/}. */
    public static final String REPOSITORY_URL = "http://127.0.0.1:" + REPOSITORY_PORT;

    /**
     * Returns the address a task reads a repository with a credential at, through its broker.
     *
     * @param name The repository's name.
     * @return {@code http://127.0.0.1:9421/<name>/}.
     */
    public static String repositoryUrl(String name) {
        return REPOSITORY_URL + "/" + name + "/";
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
        return new TaskWiring(gateAddress, gatePort, box, services);
    }

    /**
     * Returns a copy with the task's network services up.
     *
     * @param endpoints Where the task reaches them on this host.
     * @return New wiring.
     */
    public TaskWiring withServices(final List<HostEndpoint> endpoints) {
        return new TaskWiring(gateAddress, gatePort, mailbox, endpoints);
    }
}
