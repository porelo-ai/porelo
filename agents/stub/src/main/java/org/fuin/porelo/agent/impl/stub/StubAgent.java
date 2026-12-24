package org.fuin.porelo.agent.impl.stub;

import org.fuin.porelo.agent.api.Agent;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.AgentMain;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * The agent the acceptance suite drives.
 *
 * <p>It exists so the suite keeps working once the real agents live in their own repositories.
 * Nothing around it is faked: a real image is built, a real container runs, and the firewall and
 * credential proxy are the ones Porelo ships. Only the tool inside is ours - a short script the
 * definition writes into the image, which asks for one name it is granted and one it is refused,
 * and redeems its task token through the proxy.
 *
 * <p>That is a stronger test than a vendor CLI for the parts the core owns, because those reaches
 * are deliberate rather than a side effect of whatever the vendor shipped that month. What it
 * cannot tell you is whether a real CLI honors a socket or stays inside its declared domains - that
 * belongs to the agent's own repository.
 *
 * <p>The adapter names its functions explicitly. Behaviors expressible as data call the agent API's
 * helpers with {@code stub.yaml}; the login extractor and output readers are implemented here.
 */
public final class StubAgent implements Agent {

    /** Where {@code stub.yaml} writes the tool; {@code binary} in the definition names it. */
    static final String TARGET = "/usr/local/bin/porelo-stub-cli";

    /**
     * The name of the adapter directory a copy of this binary is installed in to be an agent that
     * declares no session id - the same stub otherwise - so a suite can prove what Porelo says of
     * an agent that cannot continue a conversation.
     */
    static final String SESSIONLESS_NAME = "stub-sessionless";

    /** Names what the stub finds of itself, for the suite; unset, it cannot say. */
    static final String FINDINGS = "PORELO_AGENT_STUB_FINDINGS";

    private static final String RESOURCE = "/agent/stub.yaml";

    private final AgentDefinition definition;

    /** Constructor. */
    public StubAgent() {
        this(false);
    }

    /** Lets the suite keep a real sign-in pending until it sends input to its terminal. */
    static AgentDefinition definition(boolean awaitingInput) {
        final String source = yaml();
        final String configured =
                awaitingInput
                        ? source.replace(
                                "arguments: [\"login\"]",
                                "arguments: [\"login\", \"--wait-for-input\"]")
                        : source;
        return AgentDefinitionReader.read(new java.io.StringReader(configured), RESOURCE);
    }

    private StubAgent(final boolean sessionless) {
        this.definition =
                sessionless
                        ? sessionless()
                        : definition("yes".equals(System.getenv("PORELO_AGENT_STUB_LOGIN_WAIT")));
        if (!definition.name().equals(sessionless ? SESSIONLESS_NAME : "stub")) {
            throw new AgentException(
                    "the stub's definition names itself '" + definition.name() + "'");
        }
    }

    /**
     * Returns the agent a binary of this file name is.
     *
     * @param directory The name of the adapter directory the binary is in.
     * @return The stub, or the stub that declares no session id under {@link #SESSIONLESS_NAME}.
     */
    static StubAgent forExecutable(final String directory) {
        return new StubAgent(SESSIONLESS_NAME.equals(directory));
    }

    /**
     * Entry point of the stub agent binary.
     *
     * @param args Command line arguments.
     */
    public static void main(String[] args) {
        AgentMain.run(forExecutable(executableName()), args);
    }

    /**
     * The name of the directory the running binary is in: a copy is in an adapter directory of its
     * own, so its name is not the original's.
     */
    private static String executableName() {
        try {
            final java.nio.file.Path directory =
                    java.nio.file.Path.of("/proc/self/exe").toRealPath().getParent();
            return directory == null ? "" : String.valueOf(directory.getFileName());
        } catch (java.io.IOException ex) {
            throw new AgentException("cannot read which binary runs: " + ex.getMessage(), ex);
        }
    }

    @Override
    public AdapterDescription describe() {
        return AdapterDescription.of(
                definition.name(),
                java.util.List.of(),
                AdapterDescription.Service.of(
                        AgentContracts.AGENT,
                        java.util.List.of("api-key", "oauth"),
                        "definition",
                        "build-command",
                        "extract-credential",
                        "find",
                        "container-setup",
                        "format-log",
                        "ended",
                        "tool-events",
                        "image-layer",
                        "headless",
                        "read-usage"));
    }

    @Override
    public java.util.List<String> headlessCommand(org.fuin.porelo.agent.api.RunRequest request) {
        return org.fuin.porelo.agent.api.HeadlessCommandBuilder.build(definition, request);
    }

    @Override
    public org.fuin.porelo.agent.api.ContainerSetup containerSetup() {
        return context ->
                context.mcpServers().isEmpty()
                        ? java.util.List.of()
                        : java.util.List.of(
                                org.fuin.porelo.agent.api.ContainerFile.secret(
                                        MCP_FILE, mcpFile(context.mcpServers())));
    }

    /** The file the stub names its MCP servers in, as an agent's own settings would. */
    static final String MCP_FILE = "/home/agent/.porelo-stub/mcp.json";

    /** One entry for each server, whose token alone tells it from another at the same address. */
    private static String mcpFile(
            final java.util.List<org.fuin.porelo.agent.api.McpServer> servers) {
        final java.util.Map<String, Object> entries = new java.util.LinkedHashMap<>();
        for (final org.fuin.porelo.agent.api.McpServer server : servers) {
            entries.put(
                    server.name(),
                    java.util.Map.of(
                            "url",
                            server.address(),
                            "headers",
                            java.util.Map.of("Authorization", "Bearer " + server.token())));
        }
        return org.fuin.porelo.contracts.base.Json.write(java.util.Map.of("mcpServers", entries));
    }

    @Override
    public org.fuin.porelo.agent.api.LogFormatter logFormatter() {
        return org.fuin.porelo.agent.api.LogFormatter.plain();
    }

    @Override
    public java.util.List<org.fuin.porelo.agent.api.ToolEvent> toolEvents(String line) {
        return java.util.List.of();
    }

    @Override
    public org.fuin.porelo.agent.api.ImageLayer imageLayer() {
        return definition.imageLayer();
    }

    @Override
    public org.fuin.porelo.agent.api.HeadlessFlags headless() {
        return definition.headless();
    }

    /** What the stub's own provider answers carry: its usage in one line of any event or body. */
    private static final java.util.regex.Pattern STUB_USAGE =
            java.util.regex.Pattern.compile("stub-usage input=([0-9]{1,15}) output=([0-9]{1,15})");

    /**
     * The stub provider's usage limit, as a test marks an answer: its status 429 and a line {@code
     * stub-limit reached}, with {@code resets=<ISO-8601 UTC>} when the limit names its reset.
     */
    private static final java.util.regex.Pattern STUB_LIMIT =
            java.util.regex.Pattern.compile("stub-limit reached(?: resets=([0-9TZ:.-]{1,40}))?");

    @Override
    public org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable AnswerUsage readUsage(
            String target,
            String request,
            boolean stream,
            java.util.List<String> events,
            int status,
            java.util.Map<String, String> headers) {
        for (final String event : events) {
            final java.util.regex.Matcher limited = STUB_LIMIT.matcher(event);
            if (status == 429 && limited.find()) {
                return new org.fuin.porelo.agent.api.AnswerUsage(
                        "stub",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        java.util.List.of(),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        null,
                        true,
                        true,
                        Boolean.TRUE,
                        limited.group(1));
            }
            final java.util.regex.Matcher found = STUB_USAGE.matcher(event);
            if (found.find()) {
                return new org.fuin.porelo.agent.api.AnswerUsage(
                        "stub",
                        null,
                        null,
                        Long.valueOf(found.group(1)),
                        null,
                        null,
                        Long.valueOf(found.group(2)),
                        null,
                        java.util.List.of("input", "output"),
                        java.util.Map.of(),
                        java.util.Map.of(),
                        null,
                        true,
                        false,
                        null,
                        null);
            }
        }
        return null;
    }

    @Override
    public AgentDefinition definition() {
        return definition;
    }

    @Override
    public String toString() {
        return definition.name();
    }

    /**
     * Reads the stub's definition without its session id, and under its own name.
     *
     * <p>From the one file rather than a second copy of it, which would drift from the script it
     * installs.
     */
    private static String yaml() {
        try (java.io.InputStream in = StubAgent.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new AgentException("No agent definition at " + RESOURCE);
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException ex) {
            throw new AgentException("Cannot read " + RESOURCE, ex);
        }
    }

    private static AgentDefinition sessionless() {
        return AgentDefinitionReader.read(
                new java.io.StringReader(withoutSessionIds(yaml())),
                RESOURCE + " without session_id");
    }

    /**
     * Drops {@code session.session_id} and renames the agent, refusing a definition whose shape no
     * longer has them where this looks.
     *
     * @param yaml The stub's definition.
     * @return The same definition without its session id, named {@link #SESSIONLESS_NAME}.
     */
    static String withoutSessionIds(final String yaml) {
        final StringBuilder kept = new StringBuilder();
        boolean inIds = false;
        boolean dropped = false;
        boolean renamed = false;
        for (final String line : yaml.split("\n", -1)) {
            if (line.equals("    session_id:")) {
                inIds = true;
                dropped = true;
                continue;
            }
            if (inIds && line.startsWith("        ")) {
                continue;
            }
            inIds = false;
            if (line.equals("name: stub")) {
                kept.append("name: ").append(SESSIONLESS_NAME).append('\n');
                renamed = true;
            } else if (line.startsWith("label: ")) {
                kept.append("label: Stub Agent without session ids\n");
            } else {
                kept.append(line).append('\n');
            }
        }
        if (!dropped || !renamed) {
            throw new AgentException(
                    "the stub's definition has no 'session_id' block or 'name: stub' line to change");
        }
        return kept.toString();
    }

    /**
     * Reads what {@code porelo-stub-cli login} writes: an {@code oauth} token in a JSON file with
     * what renews it beside it - the shape a subscription login leaves - so that the type a real
     * login stores, and the attributes it hands over, are measured too and not only an API key.
     *
     * @return The extractor.
     */
    @Override
    public org.fuin.porelo.agent.api.Finder finder() {
        final String named = System.getenv(FINDINGS);
        return named == null
                ? org.fuin.porelo.agent.api.Finder.cannotSay()
                : directory -> findings(named);
    }

    /**
     * Reads what {@link #FINDINGS} names, for a suite to say what the stub finds of itself.
     *
     * @param named Sign-ins separated by {@code ;}, each {@code
     *     STATE,importable,provider,KIND,path} with an empty field for what it does not say.
     * @return The findings.
     */
    static java.util.List<org.fuin.porelo.agent.api.Finding> findings(final String named) {
        final java.util.List<org.fuin.porelo.agent.api.Finding> findings =
                new java.util.ArrayList<>();
        for (final String one : named.split(";")) {
            final String[] fields = one.split(",", -1);
            if (fields.length != 5) {
                throw new AgentException(FINDINGS + " holds a finding of other than five fields");
            }
            findings.add(
                    new org.fuin.porelo.agent.api.Finding(
                            org.fuin.porelo.agent.api.Finding.What.SIGN_IN,
                            fields[4].isEmpty() ? null : fields[4],
                            org.fuin.porelo.agent.api.Finding.SignedIn.valueOf(fields[0]),
                            fields[1].isEmpty() ? null : Boolean.valueOf(fields[1]),
                            fields[2].isEmpty() ? null : fields[2],
                            fields[3].isEmpty()
                                    ? null
                                    : org.fuin.porelo.agent.api.Finding.Kind.valueOf(fields[3])));
        }
        return java.util.List.copyOf(findings);
    }

    @Override
    public org.fuin.porelo.agent.api.CredentialExtractor credentialExtractor() {
        final org.fuin.porelo.agent.api.CredentialExtractor token = field("accessToken");
        return directory ->
                token.extract(directory)
                        .map(
                                found -> {
                                    final java.util.Map<String, String> attributes =
                                            new java.util.LinkedHashMap<>();
                                    for (final String name :
                                            java.util.List.of(
                                                    org.fuin.porelo.agent.api.Credential
                                                            .REFRESH_TOKEN,
                                                    org.fuin.porelo.agent.api.Credential.EXPIRES_AT,
                                                    org.fuin.porelo.agent.api.Credential.TOKEN_URL,
                                                    org.fuin.porelo.agent.api.Credential
                                                            .CLIENT_ID)) {
                                        field(name)
                                                .extract(directory)
                                                .ifPresent(
                                                        value ->
                                                                attributes.put(
                                                                        name, value.secret()));
                                    }
                                    return new org.fuin.porelo.agent.api.Credential(
                                            found.type(), found.secret(), attributes);
                                });
    }

    private static org.fuin.porelo.agent.api.CredentialExtractor field(final String name) {
        return new org.fuin.porelo.agent.api.JsonFieldExtractor(
                ".credentials.json", "stubOauth." + name, "oauth");
    }

    /**
     * Reads the end of the stub's run: its last act is one call to its provider through the broker,
     * and the answer it printed says whether the provider refused it.
     *
     * @param line One line of its output.
     * @return How its run ended, or {@code null} for a line that is not the provider's answer.
     */
    @Override
    public org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable AgentEnd ended(
            String line) {
        if (!line.startsWith("{")) {
            return null;
        }
        final Object parsed;
        try {
            parsed = org.fuin.porelo.contracts.base.Json.parse(line);
        } catch (RuntimeException ex) {
            return null;
        }
        if (!(parsed instanceof java.util.Map<?, ?> answer)
                || !(answer.get("type") instanceof String type)) {
            return null;
        }
        if (type.equals("error")) {
            final String message =
                    answer.get("error") instanceof java.util.Map<?, ?> error
                                    && error.get("message") instanceof String text
                            ? text
                            : "the provider refused";
            return new org.fuin.porelo.agent.api.AgentEnd(
                    false, message, org.fuin.porelo.agent.api.AgentEnd.PROVIDER, null);
        }
        return type.equals("message")
                ? new org.fuin.porelo.agent.api.AgentEnd(
                        true, "", org.fuin.porelo.agent.api.AgentEnd.AGENT, null)
                : null;
    }
}
