package org.fuin.porelo.core.project;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** The rules for the names under a project file's {@code mcp_servers}. */
public final class McpServerNames {

    private McpServerNames() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns why the servers cannot stand beside the project's credentials: a name or destination
     * that is none, or one that a task's variables could not tell from another.
     *
     * @param credentials The names under {@code credentials}.
     * @param servers Each server's name with its destination.
     * @return The reason, naming the key; {@code null} when there is none.
     */
    public static @Nullable String refusal(
            final Collection<String> credentials, final Map<String, String> servers) {
        for (final Map.Entry<String, String> server : servers.entrySet()) {
            final String key = "'mcp_servers." + printable(server.getKey()) + "'";
            if (!CredentialName.allowed(server.getKey())) {
                return key + " is no name: lower-case letters, digits, '_' and '-', at most 31";
            }
            if (!server.getValue().matches("[a-z0-9][a-z0-9-]{0,30}")) {
                return key
                        + " takes the name of a destination of kind mcp: lower-case letters, digits"
                        + " and hyphens. Porelo starts no MCP server on this machine, so it takes no"
                        + " command";
            }
            if (credentials.contains(server.getKey())) {
                return key
                        + " and 'credentials."
                        + server.getKey()
                        + "' are one name; keep only one of them";
            }
        }
        final Set<String> names = new LinkedHashSet<>(credentials);
        names.addAll(servers.keySet());
        for (final List<String> pair : CredentialName.clashes(names)) {
            if (servers.containsKey(pair.get(0)) || servers.containsKey(pair.get(1))) {
                return key(pair.get(0), servers)
                        + " and "
                        + key(pair.get(1), servers)
                        + " become one variable in a task, PORELO_TOKEN_"
                        + CredentialName.variable(pair.get(0))
                        + "; rename one of them, in the vault too";
            }
        }
        return null;
    }

    private static String key(final String name, final Map<String, String> servers) {
        return (servers.containsKey(name) ? "'mcp_servers." : "'credentials.") + name + "'";
    }

    /** What is no name may hold anything, a line break too. */
    private static String printable(final String name) {
        final String shown = name.replaceAll("[^\\x20-\\x7e]", "?");
        return shown.length() > 60 ? shown.substring(0, 60) + "..." : shown;
    }
}
