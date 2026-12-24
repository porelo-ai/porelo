package org.fuin.porelo.agent.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.contracts.adapter.agent.AgentRoutes;
import org.fuin.porelo.contracts.adapter.agent.BuildCommandAnswer;
import org.fuin.porelo.contracts.adapter.agent.BuildCommandRequest;
import org.fuin.porelo.contracts.adapter.agent.ContainerSetupAnswer;
import org.fuin.porelo.contracts.adapter.agent.ContainerSetupRequest;
import org.fuin.porelo.contracts.adapter.agent.DefinitionAnswer;
import org.fuin.porelo.contracts.adapter.agent.DefinitionRequest;
import org.fuin.porelo.contracts.adapter.agent.EndedAnswer;
import org.fuin.porelo.contracts.adapter.agent.EndedRequest;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialAnswer;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialRequest;
import org.fuin.porelo.contracts.adapter.agent.FindAnswer;
import org.fuin.porelo.contracts.adapter.agent.FindRequest;
import org.fuin.porelo.contracts.adapter.agent.FormatAnswer;
import org.fuin.porelo.contracts.adapter.agent.FormatLogAnswer;
import org.fuin.porelo.contracts.adapter.agent.FormatLogRequest;
import org.fuin.porelo.contracts.adapter.agent.FormatRequest;
import org.fuin.porelo.contracts.adapter.agent.HeadlessAnswer;
import org.fuin.porelo.contracts.adapter.agent.HeadlessRequest;
import org.fuin.porelo.contracts.adapter.agent.ImageLayerAnswer;
import org.fuin.porelo.contracts.adapter.agent.ImageLayerRequest;
import org.fuin.porelo.contracts.adapter.agent.NotSupported;
import org.fuin.porelo.contracts.adapter.agent.ReadUsageAnswer;
import org.fuin.porelo.contracts.adapter.agent.ReadUsageRequest;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsAnswer;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.DescribedCalls;
import org.jspecify.annotations.Nullable;

/**
 * Serves one agent over its socket.
 *
 * <p>Linked into the agent's own binary, not into Porelo. An agent's {@code main} is therefore
 * three lines, and every agent answers the same calls in the same way - the differences live in the
 * {@link Agent} it was given, which is where they belong.
 */
public class AgentServer implements AutoCloseable {

    private final Agent agent;

    private final Path socket;

    private final HttpServer server;

    /**
     * Binds the socket and registers the protocol.
     *
     * @param agent The agent to serve.
     * @param socket Where to create the socket.
     * @throws AgentException If the socket cannot be created.
     */
    public AgentServer(Agent agent, Path socket) {
        this(agent, socket, UnaryOperator.identity());
    }

    /**
     * Binds the socket and registers the protocol, with something around each call.
     *
     * @param agent The agent to serve.
     * @param socket Where to create the socket.
     * @param around Gives the routes with what stands around each call, such as a span.
     * @throws AgentException If the socket cannot be created.
     */
    public AgentServer(Agent agent, Path socket, UnaryOperator<ContractRoutes> around) {
        this.agent = agent;
        this.socket = socket;
        try {
            this.server = HttpServer.bind(settings(agent, socket, around));
        } catch (IOException ex) {
            throw new AgentException("Cannot create the agent's socket at " + socket, ex);
        }
    }

    /**
     * Returns what is served for an agent, before its socket is bound.
     *
     * @param agent The agent.
     * @param socket Where the socket is created.
     * @param around Gives the routes with what stands around each call.
     * @return The settings, the routes of the agent's contract among them.
     */
    static HttpServer.Settings settings(
            final Agent agent, final Path socket, final UnaryOperator<ContractRoutes> around) {
        final AdapterDescription description = agent.describe().checked(AgentContracts.KNOWN);
        return AdapterHttp.serving(
                socket,
                description,
                List.of(
                        around.apply(
                                AgentRoutes.of(
                                        new Calls(agent),
                                        operation -> Allowed.OWNER,
                                        DescribedCalls.guard(
                                                AgentContracts.AGENT,
                                                description,
                                                NotSupported::new)))));
    }

    /**
     * Returns the agent being served.
     *
     * @return The agent.
     */
    public Agent agent() {
        return agent;
    }

    /**
     * Returns the socket path.
     *
     * @return Path Porelo connects to.
     */
    public Path socketPath() {
        return socket;
    }

    /** Serves until the process is stopped. */
    public void serve() {
        server.run();
    }

    @Override
    public void close() {
        server.close();
    }

    /** Hands each call of the contract to the agent. */
    private static final class Calls
            implements org.fuin.porelo.contracts.adapter.agent.AgentServer {

        private final Agent agent;

        Calls(final Agent agent) {
            this.agent = agent;
        }

        @Override
        public DefinitionAnswer definition(final Call<DefinitionRequest> call) {
            return new DefinitionAnswer(AgentRecords.definition(agent.definition()));
        }

        @Override
        public ExtractCredentialAnswer extractCredential(
                final Call<ExtractCredentialRequest> call) {
            final ExtractCredentialRequest request = call.request();
            return AgentRecords.credential(
                    agent.credentialExtractor()
                            .extract(
                                    Path.of(request.configDirectory()), given(request.provider())));
        }

        @Override
        public FindAnswer find(final Call<FindRequest> call) {
            final Path directory = Path.of(call.request().configDirectory());
            try {
                return AgentRecords.findings(agent.finder().find(directory));
            } catch (IOException ex) {
                // An error answered, not the connection closed, which serves the whole start.
                // Without its words: a path it failed on may hold anything.
                throw new AgentException("Find could not read what it looks at");
            }
        }

        @Override
        public ContainerSetupAnswer containerSetup(final Call<ContainerSetupRequest> call) {
            final ContainerSetupRequest request = call.request();
            final String endpoint = request.endpoint();
            final String provider = request.provider();
            return AgentRecords.files(
                    agent.containerSetup()
                            .files(
                                    new SetupContext(
                                            request.token(),
                                            request.credentialType(),
                                            request.workspace(),
                                            endpoint == null ? "" : endpoint,
                                            provider == null ? "" : provider,
                                            subagents(request.subagents()),
                                            AgentRecords.mcpServers(request.mcpServers()))));
        }

        @Override
        public BuildCommandAnswer buildCommand(final Call<BuildCommandRequest> call) {
            final BuildCommandRequest request = call.request();
            return new BuildCommandAnswer(
                    agent.headlessCommand(
                            new RunRequest(
                                    request.prompt(),
                                    given(request.model()),
                                    maxTurns(request.maxTurns()),
                                    given(request.resumeSession()),
                                    Boolean.TRUE.equals(request.verbose()),
                                    Boolean.TRUE.equals(request.machineReadable()),
                                    subagents(request.subagents()))));
        }

        @Override
        public FormatAnswer format(final Call<FormatRequest> call) {
            // Line by line, in place: the whole file was read for every update of a console that
            // shows its end.
            final List<@Nullable String> formatted = new ArrayList<>();
            for (final String line : call.request().lines()) {
                formatted.add(agent.logFormatter().format(line));
            }
            return new FormatAnswer(formatted);
        }

        @Override
        public void formatLog(
                final Call<FormatLogRequest> call, final Answers<? super FormatLogAnswer> answers)
                throws IOException {
            final List<String> formatted = new ArrayList<>();
            for (final String line : Files.readAllLines(Path.of(call.request().source()))) {
                final String shown = agent.logFormatter().format(line);
                if (shown != null) {
                    formatted.add(shown);
                }
            }
            for (int i = 0; i < formatted.size() - 1; i++) {
                answers.more(new FormatLogAnswer(formatted.get(i)));
            }
            answers.last(new FormatLogAnswer(formatted.isEmpty() ? null : formatted.getLast()));
        }

        @Override
        public EndedAnswer ended(final Call<EndedRequest> call) {
            return AgentRecords.ended(agent.ended(call.request().line()));
        }

        @Override
        public ToolEventsAnswer toolEvents(final Call<ToolEventsRequest> call) {
            // A batch, line by line: each event names the index of its line, which the agent's own
            // mapping cannot know.
            final List<String> lines = call.request().lines();
            final List<ToolEvent> events = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                for (final ToolEvent event : agent.toolEvents(lines.get(i))) {
                    events.add(event.atLine(i));
                }
            }
            return AgentRecords.toolEvents(events);
        }

        @Override
        public ImageLayerAnswer imageLayer(final Call<ImageLayerRequest> call) {
            final ImageLayer layer = agent.imageLayer();
            return new ImageLayerAnswer(layer.asRoot(), layer.asAgent());
        }

        @Override
        public HeadlessAnswer headless(final Call<HeadlessRequest> call) {
            return AgentRecords.headless(agent.headless());
        }

        @Override
        public ReadUsageAnswer readUsage(final Call<ReadUsageRequest> call) {
            final ReadUsageRequest request = call.request();
            if (request.status() < 100 || request.status() > 599) {
                throw new AgentException("ReadUsage takes an HTTP status of 100 to 599");
            }
            final AnswerUsage usage =
                    agent.readUsage(
                            request.target(),
                            request.request(),
                            request.stream(),
                            request.events(),
                            (int) request.status(),
                            Map.copyOf(request.headers()));
            return new ReadUsageAnswer(usage == null ? null : AgentRecords.usage(usage));
        }

        private static @Nullable String given(final @Nullable String value) {
            return value == null || value.isBlank() ? null : value;
        }

        /**
         * Returns how many subagents the task allows, 0 when none was sent.
         *
         * @param sent The number sent, or {@code null}.
         * @return The number.
         * @throws AgentException If it is not from 0 up to the bound: read as a lower one, it would
         *     bound the agent to something nobody asked for.
         */
        private static int subagents(final @Nullable Long sent) {
            if (sent == null) {
                return 0;
            }
            final Integer subagents = SubagentLimit.wholeNumber(sent);
            if (subagents == null) {
                throw new AgentException(
                        "subagents takes a whole number from 0 to "
                                + SubagentLimit.MOST
                                + ", not "
                                + sent);
            }
            return subagents;
        }

        private static @Nullable Integer maxTurns(final @Nullable Long sent) {
            if (sent == null) {
                return null;
            }
            if (sent != sent.intValue()) {
                throw new InvalidParameter("maxTurns");
            }
            return sent.intValue();
        }
    }
}
