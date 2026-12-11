package org.fuin.porelo.agent.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Serves one agent over varlink.
 *
 * <p>Linked into the agent's own binary, not into Porelo. An agent's {@code main} is therefore
 * three lines, and every agent answers the same calls in the same way - the differences live in the
 * {@link Agent} it was given, which is where they belong.
 */
public class AgentServer implements AutoCloseable {

    private final Agent agent;

    private final AdapterDescription description;

    private final VarlinkServer server;

    /**
     * Binds the socket and registers the protocol.
     *
     * @param agent The agent to serve.
     * @param socket Where to create the socket.
     */
    public AgentServer(Agent agent, Path socket) {

        this.agent = agent;
        this.description = agent.describe().checked(AgentContracts.KNOWN);
        this.server =
                new VarlinkServer(socket, AdapterProtocol.INTERFACE)
                        .describedBy(idl(AdapterProtocol.class, AdapterProtocol.INTERFACE));

        server.method(
                "Describe",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(description.asMap()));

        server.serving(AgentProtocol.INTERFACE, idl(AgentServer.class, AgentProtocol.INTERFACE));

        method(
                "definition",
                "Definition",
                (caller, parameters, replies) ->
                        replies.last(
                                Map.of(
                                        "definition",
                                        AgentDefinitionJson.write(agent.definition()))));

        method(
                "extract-credential",
                "ExtractCredential",
                (caller, parameters, replies) -> {
                    final Object directory = parameters.get("configDirectory");
                    if (!(directory instanceof String path)) {
                        throw new AgentException("ExtractCredential needs a configDirectory");
                    }
                    final Optional<Credential> credential =
                            agent.credentialExtractor()
                                    .extract(Path.of(path), optional(parameters, "provider"));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("found", Boolean.valueOf(credential.isPresent()));
                    credential.ifPresent(
                            value -> {
                                answer.put("type", value.type());
                                answer.put("secret", value.secret());
                                answer.put("attributes", value.attributes());
                                if (value.provider() != null) {
                                    answer.put("provider", value.provider());
                                }
                            });
                    replies.last(answer);
                });

        method(
                "find",
                "Find",
                (caller, parameters, replies) -> {
                    if (!(parameters.get("configDirectory") instanceof String path)) {
                        throw new AgentException("Find needs a configDirectory");
                    }
                    final List<Finding> found;
                    try {
                        found = agent.finder().find(Path.of(path));
                    } catch (java.io.IOException ex) {
                        // An error answered, not the connection closed, which serves the whole
                        // start. Without its words: a path it failed on may hold anything.
                        throw new AgentException("Find could not read what it looks at");
                    }
                    final List<Map<String, Object>> findings = new ArrayList<>();
                    for (final Finding finding : found) {
                        findings.add(finding.asMap());
                    }
                    replies.last(Map.of("findings", findings));
                });

        method(
                "container-setup",
                "ContainerSetup",
                (caller, parameters, replies) -> {
                    final List<Map<String, Object>> files = new java.util.ArrayList<>();
                    final SetupContext context =
                            new SetupContext(
                                    String.valueOf(parameters.get("token")),
                                    String.valueOf(parameters.get("credentialType")),
                                    String.valueOf(parameters.get("workspace")),
                                    text(parameters.get("endpoint")),
                                    text(parameters.get("provider")),
                                    subagents(parameters));
                    for (final ContainerFile file : agent.containerSetup().files(context)) {
                        final Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("path", file.path());
                        entry.put("content", file.content());
                        entry.put("ownerOnly", Boolean.valueOf(file.ownerOnly()));
                        files.add(entry);
                    }
                    replies.last(Map.of("files", files));
                });

        method(
                "build-command",
                "BuildCommand",
                (caller, parameters, replies) -> {
                    final Object prompt = parameters.get("prompt");
                    if (!(prompt instanceof String text)) {
                        throw new AgentException("BuildCommand needs a prompt");
                    }
                    final RunRequest request =
                            new RunRequest(
                                    text,
                                    optional(parameters, "model"),
                                    integer(parameters, "maxTurns"),
                                    optional(parameters, "resumeSession"),
                                    Boolean.TRUE.equals(parameters.get("verbose")),
                                    Boolean.TRUE.equals(parameters.get("machineReadable")),
                                    subagents(parameters));
                    replies.last(Map.of("command", agent.headlessCommand(request)));
                });

        method(
                "format-log",
                "Format",
                (caller, parameters, replies) -> {
                    // Line by line, in place: the whole file was read for every update of a console
                    // that shows its end.
                    final List<@org.jspecify.annotations.Nullable String> formatted =
                            new ArrayList<>();
                    if (parameters.get("lines") instanceof List<?> lines) {
                        for (final Object line : lines) {
                            formatted.add(
                                    line instanceof String text
                                            ? agent.logFormatter().format(text)
                                            : null);
                        }
                    }
                    replies.last(Map.of("lines", formatted));
                });

        method(
                "ended",
                "Ended",
                (caller, parameters, replies) -> {
                    final AgentEnd ended =
                            parameters.get("line") instanceof String line
                                    ? agent.ended(line)
                                    : null;
                    replies.last(ended == null ? Map.of() : Map.of("ended", ended.asMap()));
                });

        method(
                "tool-events",
                "ToolEvents",
                (caller, parameters, replies) -> {
                    // A batch, line by line: each event names the index of its line, which the
                    // agent's own mapping cannot know.
                    final List<Map<String, Object>> events = new ArrayList<>();
                    if (parameters.get("lines") instanceof List<?> lines) {
                        for (int i = 0; i < lines.size(); i++) {
                            if (lines.get(i) instanceof String line) {
                                for (final ToolEvent event : agent.toolEvents(line)) {
                                    events.add(event.atLine(i).asMap());
                                }
                            }
                        }
                    }
                    replies.last(Map.of("events", events));
                });

        method(
                "format-log",
                "FormatLog",
                (caller, parameters, replies) -> {
                    final Object source = parameters.get("source");
                    if (!(source instanceof String path)) {
                        throw new AgentException("FormatLog needs a source");
                    }
                    if (!replies.streaming()) {
                        // Answering a non-streaming FormatLog with one line would look like it
                        // worked and then deliver nothing.
                        throw new AgentException("FormatLog requires more=true");
                    }
                    final List<String> formatted = new ArrayList<>();
                    for (final String line : java.nio.file.Files.readAllLines(Path.of(path))) {
                        final String shown = agent.logFormatter().format(line);
                        if (shown != null) {
                            formatted.add(shown);
                        }
                    }
                    for (int i = 0; i < formatted.size() - 1; i++) {
                        replies.more(Map.of("line", formatted.get(i)));
                    }
                    replies.last(
                            formatted.isEmpty()
                                    ? Map.of()
                                    : Map.of("line", formatted.get(formatted.size() - 1)));
                });

        method(
                "image-layer",
                "ImageLayer",
                (caller, parameters, replies) -> {
                    final ImageLayer layer = agent.imageLayer();
                    replies.last(Map.of("asRoot", layer.asRoot(), "asAgent", layer.asAgent()));
                });

        method(
                "read-usage",
                "ReadUsage",
                (caller, parameters, replies) -> {
                    if (!(parameters.get("target") instanceof String target)
                            || !(parameters.get("request") instanceof String request)
                            || !(parameters.get("stream") instanceof Boolean stream)
                            || !(parameters.get("events") instanceof List<?> blocks)
                            || !(parameters.get("status") instanceof Number number)
                            || !(parameters.get("headers") instanceof Map<?, ?> given)) {
                        throw new AgentException(
                                "ReadUsage needs a target, a request, a stream flag, events, a"
                                        + " status and headers");
                    }
                    final java.util.OptionalLong whole =
                            org.fuin.porelo.wire.varlink.VarlinkNumbers.whole(number);
                    if (whole.isEmpty() || whole.getAsLong() < 100 || whole.getAsLong() > 599) {
                        throw new AgentException("ReadUsage takes an HTTP status of 100 to 599");
                    }
                    final Map<String, String> headers = new java.util.LinkedHashMap<>();
                    for (final Map.Entry<?, ?> header : given.entrySet()) {
                        if (!(header.getKey() instanceof String name)
                                || !(header.getValue() instanceof String value)) {
                            throw new AgentException("ReadUsage takes headers that are text");
                        }
                        headers.put(name, value);
                    }
                    final List<String> events = new ArrayList<>();
                    for (final Object block : blocks) {
                        if (!(block instanceof String text)) {
                            throw new AgentException("ReadUsage takes events that are text");
                        }
                        events.add(text);
                    }
                    final AnswerUsage usage =
                            agent.readUsage(
                                    target,
                                    request,
                                    stream,
                                    events,
                                    (int) whole.getAsLong(),
                                    Map.copyOf(headers));
                    replies.last(usage == null ? Map.of() : Map.of("usage", usage.asMap()));
                });

        method(
                "headless",
                "Headless",
                (caller, parameters, replies) -> {
                    final HeadlessFlags flags = agent.headless();
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("promptFlag", flags.promptFlag());
                    if (flags.modelFlag() != null) {
                        answer.put("modelFlag", flags.modelFlag());
                    }
                    if (flags.maxTurnsFlag() != null) {
                        answer.put("maxTurnsFlag", flags.maxTurnsFlag());
                    }
                    if (flags.verboseFlag() != null) {
                        answer.put("verboseFlag", flags.verboseFlag());
                    }
                    answer.put("outputFormatFlags", flags.outputFormatFlags());
                    replies.last(answer);
                });
    }

    private void method(
            final String function, final String name, final VarlinkServer.Method method) {
        server.method(
                AgentProtocol.INTERFACE,
                name,
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    try {
                        description.requireServes(AgentContracts.AGENT.name(), function);
                        method.call(caller, parameters, replies);
                    } catch (FunctionNotSupported ex) {
                        throw new VarlinkException(
                                AgentProtocol.NOT_SUPPORTED, Map.of("function", ex.function()));
                    }
                });
    }

    private static String idl(final Class<?> owner, final String iface) {
        try (InputStream in = owner.getResourceAsStream(iface + ".varlink")) {
            if (in == null) {
                throw new IllegalStateException("The jar has no " + iface + ".varlink");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + iface + ".varlink", ex);
        }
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
        return server.socketPath();
    }

    /**
     * Returns the server its methods are registered on, for a test that reads which callers each
     * one answers.
     *
     * @return The server.
     */
    VarlinkServer varlink() {
        return server;
    }

    /** Serves until the process is stopped. */
    public void serve() {
        server.run();
    }

    @Override
    public void close() {
        server.close();
    }

    private static @Nullable String optional(Map<String, Object> parameters, String key) {
        return parameters.get(key) instanceof String value && !value.isBlank() ? value : null;
    }

    /**
     * Returns how many subagents the task allows, 0 when an older Porelo sent none.
     *
     * @param parameters The call's parameters.
     * @return The number.
     * @throws AgentException If one was sent and it is no whole number from 0 up: read as a lower
     *     one, it would bound the agent to something nobody asked for.
     */
    private static int subagents(Map<String, Object> parameters) {
        final Object given = parameters.get("subagents");
        if (given == null) {
            return 0;
        }
        final Integer subagents = SubagentLimit.wholeNumber(given);
        if (subagents == null) {
            throw new AgentException(
                    "subagents takes a whole number from 0 to "
                            + SubagentLimit.MOST
                            + ", not "
                            + (given instanceof String text ? "'" + text + "'" : given));
        }
        return subagents;
    }

    private static @Nullable Integer integer(Map<String, Object> parameters, String key) {
        return org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(parameters, key);
    }

    /**
     * Returns an optional varlink string parameter, never {@code null}.
     *
     * @param value Raw value, possibly absent.
     * @return The value, or an empty string.
     */
    private static String text(@org.jspecify.annotations.Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
