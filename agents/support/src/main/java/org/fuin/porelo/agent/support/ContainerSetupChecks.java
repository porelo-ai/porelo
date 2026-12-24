package org.fuin.porelo.agent.support;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.McpServer;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The checks a container setup makes on what Porelo hands it before writing any of it into a file
 * of the task: the task token, the workspace, the broker endpoint and the outside MCP servers. A
 * message names the agent by the display name given and never repeats the value refused, which may
 * hold a secret.
 *
 * <p>The checks guard a file writer's escaping, not a shell: a value that passes is safe to write
 * through a writer that escapes it for a TOML or JSON value, and a caller that puts one into a
 * command line quotes it there itself.
 */
public final class ContainerSetupChecks {

    /** How long a hook the setup writes may take on a machine of ordinary speed. */
    public static final Duration HOOK_TIMEOUT = Duration.ofSeconds(10);

    /** The longest workspace path, in UTF-8 bytes: Linux's {@code PATH_MAX}. */
    public static final int WORKSPACE_MAX_BYTES = 4096;

    /** A bearer token's characters: nothing that could leave a quoted value or a header. */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~+/-]+=*");

    /** A server's name as a project file may write it: nothing that could leave a file's key. */
    private static final Pattern SERVER_NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,30}");

    private final String displayName;

    /**
     * Creates the checks of one agent.
     *
     * @param displayName The agent's name as a person reads it, which every message starts with.
     */
    public ContainerSetupChecks(final String displayName) {
        if (displayName.isBlank()) {
            throw new IllegalArgumentException("A display name is never blank");
        }
        this.displayName = displayName;
    }

    /**
     * Returns the whole seconds a hook the setup writes may take: {@link #HOOK_TIMEOUT} times the
     * machine factor, rounded up, so a factor never shortens it.
     *
     * @param limits The factors Porelo gave.
     * @return The timeout in seconds.
     */
    public static long hookTimeoutSeconds(final LimitFactors limits) {
        return Math.ceilDiv(limits.machines(HOOK_TIMEOUT).toMillis(), 1000L);
    }

    /**
     * Checks a task token: not empty, and only of a bearer token's characters.
     *
     * @param token The token.
     * @return The token, unchanged.
     * @throws AgentException When it is empty or holds any other character.
     */
    public String token(final String token) {
        if (!TOKEN.matcher(token).matches()) {
            throw new AgentException(
                    displayName + " needs a nonempty task token without unsafe characters");
        }
        return token;
    }

    /**
     * Checks the task workspace: absolute, normalized, not the root, at most {@link
     * #WORKSPACE_MAX_BYTES} bytes in UTF-8, and without a control character or a surrogate that is
     * not one half of a pair. Nothing is escaped: the caller writes the path through a writer that
     * escapes it for the file it goes into, and escaping here as well would double that.
     *
     * @param workspace The workspace path in the container.
     * @return The path, unchanged.
     * @throws AgentException When it is relative, not normalized, the root, too long, or holds a
     *     control character or an unpaired surrogate.
     */
    public String trustedWorkspace(final String workspace) {
        if (!workspace.startsWith("/")
                || workspace.chars().anyMatch(Character::isISOControl)
                // An unpaired surrogate is its own code point, and names no file.
                || workspace
                        .codePoints()
                        .anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)
                || workspace.getBytes(StandardCharsets.UTF_8).length > WORKSPACE_MAX_BYTES
                || List.of(workspace.substring(1).split("/", -1)).stream()
                        .anyMatch(
                                part -> part.isEmpty() || part.equals(".") || part.equals(".."))) {
            throw new AgentException(
                    displayName + " needs an absolute, normalized, non-root task workspace");
        }
        return workspace;
    }

    /**
     * Checks the broker endpoint: a plain HTTP or HTTPS address with a host, no user, query or
     * fragment, a port in range, and only visible ASCII without a quote or backslash.
     *
     * @param endpoint The endpoint.
     * @return The endpoint, unchanged.
     * @throws AgentException When it is anything else.
     */
    public String endpoint(final String endpoint) {
        final URI uri;
        try {
            uri = new URI(endpoint);
        } catch (URISyntaxException ex) {
            // Its diagnostic repeats input that may hold a credential or injected configuration.
            throw notPlain();
        }
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || uri.getPort() == 0
                || uri.getPort() > 65535
                || endpoint.chars().anyMatch(c -> c < 0x21 || c > 0x7e || c == '"' || c == '\\')) {
            throw notPlain();
        }
        return endpoint;
    }

    /**
     * Checks the outside MCP servers: each name as a project file writes one, each address as
     * {@link #endpoint} and each token as {@link #token} take it.
     *
     * @param servers The servers.
     * @return The list, unchanged.
     * @throws AgentException When one of them holds anything else.
     */
    public List<McpServer> mcpServers(final List<McpServer> servers) {
        for (final McpServer server : servers) {
            if (!SERVER_NAME.matcher(server.name()).matches()) {
                throw new AgentException(
                        displayName
                                + " needs MCP server names of lower-case letters, digits, '_' and"
                                + " '-', a letter or digit first, at most 31");
            }
            endpoint(server.address());
            token(server.token());
        }
        return servers;
    }

    private AgentException notPlain() {
        return new AgentException(displayName + " needs a plain HTTP or HTTPS broker endpoint");
    }
}
