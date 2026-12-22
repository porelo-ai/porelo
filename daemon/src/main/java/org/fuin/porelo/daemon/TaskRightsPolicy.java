package org.fuin.porelo.daemon;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;

/**
 * The daemon's lists of what a task's socket holds a method to: those taking a task or a project,
 * derived from the contract, and those whose answer is cut or held; the rules themselves are the
 * task area's.
 */
final class TaskRightsPolicy {

    private TaskRightsPolicy() {}

    /**
     * Says what is wrong with the methods a file's {@code mcp} section names, which only the daemon
     * can say: whether each is one it never offers to MCP, one it does not have, or one its marker
     * does not mean for agents, with the marker's reason.
     *
     * @param methods The names, without the interface.
     * @return One refusal per name, in order; empty when every one may be carried.
     */
    static List<String> refusals(final List<String> methods) {
        final Set<String> described = DaemonDocument.markers().keySet();
        final List<String> refused = new ArrayList<>();
        for (final String method : new LinkedHashSet<>(methods)) {
            if (McpMethods.NEVER.contains(method)) {
                refused.add(
                        "mcp.methods: '"
                                + method
                                + "' is never offered to MCP: it stops every task, removes what"
                                + " cannot be had back, or hands out a secret");
            } else if (!described.contains(method)) {
                refused.add("mcp.methods: '" + method + "' is no call this daemon has");
            } else {
                DaemonDocument.withheld(method)
                        .ifPresent(
                                reason ->
                                        refused.add(
                                                "mcp.methods: '"
                                                        + method
                                                        + "' is not meant for agents: "
                                                        + reason));
            }
        }
        return List.copyOf(refused);
    }

    /**
     * Checks a draft as {@code CheckProjectFile} answers it, adding what only the daemon can say
     * about its {@code mcp} section to what Porelo refuses anywhere.
     *
     * @param checked What the machine's check answered.
     * @param text The draft.
     * @return The answer, with any refused method.
     */
    static Map<String, Object> checked(final Map<String, Object> checked, final String text) {
        final List<String> refused = new ArrayList<>();
        if (checked.get("refused") instanceof List<?> already) {
            already.forEach(each -> refused.add(String.valueOf(each)));
        }
        try {
            ProjectReader.endpoint(new java.io.StringReader(text), "project.yml")
                    .ifPresent(
                            endpoint ->
                                    refused.addAll(TaskRightsPolicy.refusals(endpoint.methods())));
        } catch (ProjectException ex) {
            // Refused already, as the machine's check reads the same file.
        }
        final Map<String, Object> answer = new LinkedHashMap<>(checked);
        answer.put("refused", List.copyOf(refused));
        return answer;
    }

    /**
     * Reading methods held from a task: what each answers names other projects, and it has no row
     * to cut by. {@code Doctor}'s findings name projects in their text; {@code DefaultRepositories}
     * names the project that claims each repository. {@code Ecosystems} is held only when it is
     * given a checkout, which it would look into wherever it lies.
     */
    static final Set<String> HELD = Set.of("Doctor", "DefaultRepositories");

    /**
     * Reading methods meant for agents that take no project or task and are the account's or the
     * machine's by nature, and so are answered whole: the machine's egress sets, the project file's
     * schema, the methods never offered, the account's own time factors and its settings of how
     * long something holds. Every other such method is not meant for agents at all.
     */
    static final Set<String> ACCOUNT_WIDE =
            Set.of("AccountSettings", "Limits", "McpMethods", "ProjectFileSchema", "Sets");

    /**
     * The methods taking a project that the task socket does not hold to the caller's own: only
     * {@code Start}, which holds its project itself. Every read reaches only the caller's project.
     */
    static final Set<String> ANY_PROJECT = Set.of("Start");

    /**
     * Whether a section allows what Logs and Tail read: a run's lines and what it answered.
     *
     * @param endpoint The section.
     * @return Whether it names either.
     */
    static boolean readsTheRun(final McpEndpoint endpoint) {
        return endpoint.methods().contains("Logs") || endpoint.methods().contains("Tail");
    }
}
