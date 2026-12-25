package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.RuntimeRole;
import org.fuin.porelo.app.egress.EgressReport;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.jspecify.annotations.Nullable;

/**
 * Makes the task's mailbox and wiring, and starts its credential broker with its MCP route; records
 * the values and credentials it was started with.
 *
 * <p>The broker's process is recorded for the clean-up as it starts, through the wiring the launch
 * gave its {@code owned} consumer; a refusal after it came up leaves it there to be ended.
 */
final class BrokerWiring implements LaunchStep<BrokerWiringAsked, BrokerWired> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Tells the task's agent how it works and whom it can reach, and writes its guide.
         *
         * @param project The project.
         * @param container The task's container name.
         * @throws IOException When it cannot be written.
         */
        void informed(Project project, String container) throws IOException;

        /**
         * Returns the provider an agent is served by.
         *
         * @param agent The agent, or {@code null}.
         * @return The provider, or {@code null} when it has none.
         */
        @Nullable SelectedProvider provider(@Nullable InstalledAgent agent);

        /**
         * Keeps the name of the provider the agent is served by.
         *
         * @param name The name, or {@code null} for none.
         */
        void servingName(@Nullable String name);

        /**
         * Asks whether the project's file allows the task an MCP endpoint, and opens it.
         *
         * @param container The task's container name.
         * @param project The project's name.
         * @return The endpoint, or empty when there is none.
         */
        Optional<McpWiring.Endpoint> openMcp(String container, String project);

        /**
         * Keeps the key of the task's MCP endpoint where the broker reads it.
         *
         * @param container The task's container name.
         * @param key The key.
         * @return Why it was not kept, or an empty string.
         */
        String keepMcpKey(String container, String key);

        /**
         * Decides what is brokered for the task; nothing is started for it.
         *
         * @param selected The agent, or {@code null}.
         * @param extras The credentials the task is given.
         * @param mcpRoute The MCP route the broker is told, or {@code null}.
         * @return It, or {@code null} when nothing is.
         */
        CredentialWiring.@Nullable Brokered brokered(
                @Nullable InstalledAgent selected,
                Map<String, Destination> extras,
                CredentialWiring.@Nullable McpRoute mcpRoute);

        /**
         * Decides which package repositories are read through the task's broker, and says why
         * another is not; nothing is started for it.
         *
         * @param declared The task's repositories, each with the credential that reads it.
         * @return Those it serves, none when the list is empty.
         */
        List<PackagesNeed.Resolved> servedRepositories(List<PackagesNeed.Resolved> declared);

        /**
         * Chooses all ports of the task and has them held.
         *
         * @param container The task's container name.
         * @param securityClass Its class.
         * @param gate Whether it has a git gate.
         * @param broker Whether anything is brokered for it.
         * @param repositories Whether it reads a package repository through its broker.
         * @return Them.
         * @throws NetworkServices.Down When they could not be held.
         */
        NetworkServices.Ports held(
                String container,
                SecurityClass securityClass,
                boolean gate,
                boolean broker,
                boolean repositories);

        /**
         * Starts the credential broker.
         *
         * @param brokered What it serves.
         * @param container The task's container name.
         * @param port The port held for it.
         * @return What the container is given.
         */
        CredentialWiring.CredentialPlumbing startVault(
                CredentialWiring.Brokered brokered, String container, int port);

        /**
         * Writes the values the task was started with, each with its origin.
         *
         * @param container The task's container name.
         * @param values The values.
         * @param notices Where a failure to record is said.
         */
        void writeParameters(
                String container, Map<String, Parameters.Given> values, StartNotices notices);

        /**
         * Writes which credentials the task holds, by name and destination.
         *
         * @param container The task's container name.
         * @param given Each credential's name with its destination's.
         * @param notices Where a failure to record is said.
         */
        void writeCredentials(String container, Map<String, String> given, StartNotices notices);

        /**
         * Records the grants the task's credentials stand for.
         *
         * @param container The task's container name.
         * @param project The project's name.
         * @param names The credentials' names.
         */
        void recordGrants(String container, String project, Set<String> names);
    }

    /** A credential was to be brokered on a runtime where a task does not reach this host. */
    static final class NoHost extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NoHost(final String why) {
            super(why);
        }
    }

    private final PoreloContext context;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param context Where the task's mailbox is kept.
     * @param ports What it takes from the launch and from the machine.
     */
    BrokerWiring(final PoreloContext context, final Ports ports) {
        this.context = context;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<BrokerWired> run(final BrokerWiringAsked input, final StartNotices notices)
            throws IOException {
        final Project project = input.project();
        final String container = input.container();
        final TaskWorkspace workspace = input.workspace();
        final InstalledAgent selected = input.selected();

        // The mailbox, which is not in the state directory and does not go with it: a
        // conversation survives stop, start and a machine restart, and only 'remove' ends it.
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        ports.informed(project, container);

        final Map<String, String> environmentCache = new LinkedHashMap<>();

        final SelectedProvider serving = ports.provider(selected);
        ports.servingName(serving == null ? null : serving.name());
        // Every destination carries where it came from, so the report at the end of this can
        // answer "who decided this" rather than only "what is open". The same composition the
        // egress editor shows, from the same method.
        final EgressReport.Reachable reachable =
                ReviewerStart.reachable(input.parts(), selected, serving, input.projectOrigins());

        // Whether the project's file allows the task an MCP endpoint is the daemon's to say;
        // when it does, the gateway is told the route before the broker starts, with its key
        // kept where the broker reads it.
        final McpWiring.Endpoint mcp = ports.openMcp(container, project.name()).orElse(null);
        CredentialWiring.McpRoute mcpRoute = null;
        if (mcp != null) {
            mcpRoute =
                    new CredentialWiring.McpRoute(
                            McpWiring.destination(mcp.socket()),
                            TaskSecrets.mcpKeyEntry(container));
            final String unkept = ports.keepMcpKey(container, mcp.token());
            if (!unkept.isEmpty()) {
                throw new McpWiring.Refused(McpWiring.Refusal.KEY_NOT_KEPT, unkept);
            }
        }
        final CredentialWiring.Brokered brokered =
                ports.brokered(selected, input.extras(), mcpRoute);
        if (brokered != null && context.host().isEmpty()) {
            throw new NoHost(RuntimeRole.HOST.refusal("a task with a brokered credential"));
        }
        // Before the ports: a task whose broker serves no repository gets none for it.
        final List<PackagesNeed.Resolved> repositories =
                ports.servedRepositories(ReviewerStart.repositories(input.parts(), input.readBy()));
        if (!repositories.isEmpty() && context.host().isEmpty()) {
            throw new NoHost(
                    RuntimeRole.HOST.refusal(
                            "a task that reads a package repository with a credential"));
        }
        // Before any helper: from here no other account's program can take one of them.
        final NetworkServices.Ports held =
                ports.held(
                        container,
                        project.securityClass(),
                        workspace != null,
                        brokered != null,
                        !repositories.isEmpty());
        if (workspace != null) {
            workspace.listensOn(held.gate());
        }
        final TaskWiring taskWiring =
                new TaskWiring(
                        workspace == null ? null : TaskWorkspace.gateAddress(),
                        held.gate(),
                        held.broker(),
                        held.repositories(),
                        mailbox.box(),
                        List.of());
        final CredentialWiring.CredentialPlumbing plumbing =
                brokered == null ? null : ports.startVault(brokered, container, held.broker());
        if (mcp != null && plumbing == null) {
            throw new McpWiring.Refused(
                    McpWiring.Refusal.NO_GATEWAY,
                    "the gateway did not come up, so this task's MCP endpoint is unreachable");
        }
        // With each value's origin, so a branch named from one can be traced back.
        ports.writeParameters(container, input.values(), notices);
        if (!input.extras().isEmpty()) {
            // By name and destination, for anything that asks what the task holds; never a
            // token.
            final Map<String, String> given = new LinkedHashMap<>();
            input.extras()
                    .forEach(
                            (name, destination) -> {
                                if (destination.takesKey()) {
                                    given.put(name, destination.name());
                                }
                            });
            ports.writeCredentials(container, given, notices);
            ports.recordGrants(container, project.name(), given.keySet());
        }
        return new StepOutcome.GoOn<>(
                new BrokerWired(
                        taskWiring,
                        environmentCache,
                        serving,
                        new java.util.ArrayList<>(reachable.domains()),
                        new LinkedHashMap<>(reachable.origins()),
                        mcp,
                        plumbing,
                        repositories));
    }
}
